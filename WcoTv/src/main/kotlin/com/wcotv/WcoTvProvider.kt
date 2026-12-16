package com.wcotv

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import kotlin.random.Random

/** Port of the Aniyomi WcoTv extension (WcoTheme, useOldIframeExtractor = true, excludeRootUrlEntries = true). */
class WcoTvProvider : MainAPI() {
    override var mainUrl = "https://www.wco.tv"
    override var name = "WcoTv"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.Cartoon)

    // The embed server makes you wait after the "ad-verify" beacon (Aniyomi default: 12s).
    private val antiBotDelayMs = 12_000L

    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.0.0 Safari/537.36"

    private val siteHeaders
        get() = mapOf("User-Agent" to desktopUa, "Referer" to "$mainUrl/", "Origin" to mainUrl)

    override val mainPage = mainPageOf(
        "popular" to "Popular",
        "recent" to "Recent Releases",
        "added" to "Recently Added",
    )

    // ============================ Home / Search ============================

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst(".recent-release-episodes a, .img a") ?: selectFirst("a") ?: return null
        val href = anchor.attr("href").takeIf { it.isNotBlank() } ?: return null
        val title = anchor.ownText().ifBlank {
            selectFirst("img[alt]")?.attr("alt").orEmpty().ifBlank { text() }
        }.trim().ifBlank { return null }
        val poster = fixUrlNull(selectFirst("img[src]")?.attr("src"))
        return newAnimeSearchResponse(title, fixUrl(href), TvType.Anime) {
            this.posterUrl = poster
            this.posterHeaders = siteHeaders
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(mainUrl, headers = siteHeaders).document
        val selector = when (request.data) {
            "popular" -> "div#sidebar_right2 ul.items > li"
            "recent" -> "div.recent-release:contains(Recent Releases) + div > ul > li"
            else -> "div.recent-release:contains(Recently Added) + div > ul > li"
        }
        val items = doc.select(selector)
            .mapNotNull { runCatching { it.toSearchResult() }.getOrNull() }
            // excludeRootUrlEntries = true
            .filterNot { it.url.trimEnd('/') == mainUrl.trimEnd('/') }
        return newHomePageResponse(HomePageList(request.name, items), hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.post(
            "$mainUrl/search",
            headers = siteHeaders,
            data = mapOf("catara" to query, "konuara" to "series"),
        ).document
        return doc.select("div#sidebar_right2 li")
            .mapNotNull { runCatching { it.toSearchResult() }.getOrNull() }
    }

    // ================================ Details ==============================

    private val episodeTitleRegex = Regex("(Season (\\d+) )?Episode (\\d+) (.*)")

    private data class ParsedEp(val url: String, val name: String, val season: Int?, val number: Int?, val dub: Boolean)

    private fun parseEpisodes(doc: Document): List<ParsedEp> =
        doc.select("div.cat-eps, div#episodeList a.dark-episode-item, nav#sidebarEpisodeList a.sidebar-episode-item")
            .mapNotNull { el ->
                runCatching {
                    val a = if (el.tagName() == "a") el else el.selectFirst("a")!!
                    val href = fixUrl(a.attr("href"))
                    val title = a.selectFirst("span")?.text() ?: el.text()
                    val m = episodeTitleRegex.find(title)
                    if (m != null) {
                        val (_, s, e, t) = m.destructured
                        val season = s.toIntOrNull()
                        val ep = e.toIntOrNull()
                        val name = buildString {
                            season?.let { append("Season $it - ") }
                            ep?.let { append("Episode $it: ") }
                            append(t.trim())
                        }
                        ParsedEp(href, name, season, ep, name.contains("dub", true))
                    } else {
                        ParsedEp(href, title, null, null, title.contains("dub", true))
                    }
                }.getOrNull()
            }

    override suspend fun load(url: String): LoadResponse {
        var pageUrl = url
        var doc = app.get(pageUrl, headers = siteHeaders).document
        var eps = parseEpisodes(doc)

        // Entry may point at an episode page (e.g. added from "Recent Releases"): hop to the series page.
        if (eps.isEmpty()) {
            doc.selectFirst("div.header-tag h2 a")?.attr("href")?.takeIf { it.isNotBlank() }?.let {
                pageUrl = fixUrl(it)
                doc = app.get(pageUrl, headers = siteHeaders).document
                eps = parseEpisodes(doc)
            }
        }

        val title = doc.selectFirst("div.video-title a")?.text()
            ?: doc.selectFirst("div.header-tag h2 a")?.text()
            ?: doc.selectFirst("div.video-title h1")?.text()
            ?: doc.selectFirst("div.baslikCell h1")?.text()
            ?: throw ErrorLoadingException("Could not find title")
        val poster = fixUrlNull(doc.selectFirst("div#sidebar_cat img")?.attr("src"))
        val plot = doc.selectFirst("div#sidebar_cat p")?.text()
        val tags = doc.select("div#sidebar_cat > a").map { it.text() }.filter { it.isNotBlank() }

        // Site lists newest first; sort by season/episode ascending.
        suspend fun List<ParsedEp>.toEpisodes() = sortedWith(compareBy({ it.season ?: 1 }, { it.number ?: 0 }))
            .map { p ->
                newEpisode(p.url) {
                    name = p.name
                    season = p.season
                    episode = p.number
                }
            }

        val episodes = if (eps.isEmpty()) {
            val epName = doc.select(".video-title").text().ifBlank { title }
            listOf(newEpisode(pageUrl) { name = epName })
        } else null

        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            this.posterUrl = poster
            this.posterHeaders = siteHeaders
            this.plot = plot
            this.tags = tags
            if (episodes != null) {
                addEpisodes(DubStatus.Subbed, episodes)
            } else {
                val (dubbed, subbed) = eps.reversed().partition { it.dub }
                if (subbed.isNotEmpty()) addEpisodes(DubStatus.Subbed, subbed.toEpisodes())
                if (dubbed.isNotEmpty()) addEpisodes(DubStatus.Dubbed, dubbed.toEpisodes())
            }
        }
    }

    // ================================ Links ================================

    private class CapacityException(msg: String) : Exception(msg)

    private val premiumMarkers = listOf(
        "this video is for premium users",
        "premium users only",
        "become a premium user now!",
        "start your premium journey",
    )

    private val capacityMarkers = listOf(
        "servers busy",
        "servers are currently at full capacity",
        "servers are currently running at full capacity",
        "all servers are at full capacity",
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodeUrl = data
        val document = app.get(episodeUrl, headers = siteHeaders).document

        val pageText = document.text().lowercase()
        if (premiumMarkers.any { it in pageText }) {
            throw ErrorLoadingException("This video is only available to WCO Premium subscribers.")
        }

        val iframeUrl = decodeIframeUrl(document)
        var found = false
        try {
            found = parseIframe(iframeUrl, episodeUrl, callback)
        } catch (e: CapacityException) {
            throw ErrorLoadingException(e.message ?: "WCO's free servers are full.")
        }
        return found
    }

    /** "Old iframe extractor": the episode page hides the iframe in a base64 + char-shift obfuscated script. */
    private fun decodeIframeUrl(document: Document): String {
        val script = document.selectFirst("script:containsData(decodeURIComponent)")?.data()
            ?: throw ErrorLoadingException("No script found in the episode page")

        val list = Regex("\"([^\"]+)\"")
            .findAll(script.substringAfter("[").substringBefore("]"))
            .map { it.groupValues[1] }
            .toList()
        val shift = script.substringAfterLast("- ").substringBefore(");").trim().toInt()
        val html = list.joinToString("") {
            (String(Base64.decode(it, Base64.DEFAULT)).replace(Regex("\\D"), "").toInt() - shift)
                .toChar().toString()
        }
        return Jsoup.parse(html).selectFirst("iframe")?.attr("src")
            ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No iframe found in the episode page")
    }

    private fun chromeHeaders(extra: Map<String, String>) = mapOf(
        "User-Agent" to desktopUa,
        "Accept-Language" to "en-US,en;q=0.9",
        "Dnt" to "1",
        "Sec-Ch-Ua" to "\"Not=A?Brand\";v=\"99\", \"Google Chrome\";v=\"151\", \"Chromium\";v=\"151\"",
        "Sec-Ch-Ua-Mobile" to "?0",
        "Sec-Ch-Ua-Platform" to "\"Windows\"",
    ) + extra

    private suspend fun parseIframe(
        iframeLink: String,
        episodeReferer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (iframeLink.contains("vhs.watchanimesub")) return parsePremiumHls(iframeLink, callback)
        if (!iframeLink.contains("embed.wcostream")) return false

        val uri = URI(iframeLink)
        val iframeDomain = "https://${uri.host}"
        val pid = Regex("[?&]pid=([^&]+)").find(iframeLink)?.groupValues?.get(1) ?: return false

        // The server tracks a session; carry cookies across all embed requests manually.
        val jar = mutableMapOf<String, String>()
        fun merge(r: com.lagradost.nicehttp.NiceResponse) { jar.putAll(r.cookies) }

        val navHeaders = mapOf(
            "User-Agent" to desktopUa,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
            "Referer" to episodeReferer,
            "Sec-Fetch-Dest" to "iframe",
            "Sec-Fetch-Site" to "cross-site",
        )

        // 1. index page, 1b. pre-init.js, 1c. bait ad script (server tracks these sub-resource requests)
        merge(app.get(iframeLink, headers = navHeaders, cookies = jar))
        runCatching { merge(app.get("$iframeDomain/inc/embed/pre-init.js?v2", headers = navHeaders, cookies = jar)) }
        runCatching { merge(app.get("$iframeDomain/assets/ads/advertisement.js", headers = navHeaders, cookies = jar)) }

        // 2. simulate script execution, then send the "clear" beacon
        Thread.sleep(300)
        val nonce = ByteArray(16).also { Random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val beaconBody = """{"nonce":"$nonce","status":"clear","id":"$pid"}"""
        merge(
            app.post(
                "$iframeDomain/ad-verify",
                headers = chromeHeaders(
                    mapOf(
                        "Accept" to "*/*",
                        "Origin" to iframeDomain,
                        "Referer" to iframeLink,
                        "Sec-Fetch-Dest" to "empty",
                        "Sec-Fetch-Mode" to "cors",
                        "Sec-Fetch-Site" to "same-origin",
                    )
                ),
                cookies = jar,
                requestBody = beaconBody.toRequestBody("application/json".toMediaType()),
            )
        )

        // 3+4. fetch the real player page right away; only wait out the anti-bot delay if the server isn't ready.
        val embedHeaders = chromeHeaders(
            mapOf(
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
                "Priority" to "u=0, i",
                "Referer" to iframeLink,
                "Sec-Fetch-Dest" to "iframe",
                "Sec-Fetch-Mode" to "navigate",
                "Sec-Fetch-Site" to "same-origin",
                "Sec-Fetch-Storage-Access" to "none",
                "Sec-Fetch-User" to "?1",
                "Upgrade-Insecure-Requests" to "1",
            )
        )
        // Keep the iframe's original query params (pid, etc.) and append the nonce, like the original does.
        val query = uri.rawQuery?.let { "$it&" } ?: ""
        val oldUrl = "$iframeDomain/inc/embed/video-js-old.php?${query}n=$nonce"
        val newUrl = "$iframeDomain/inc/embed/video-js.php?${query}n=$nonce"

        var playerBody = ""
        var lastCode = 0
        var script: String? = null
        // First try immediately (a browser gets the player instantly), then fall back to the full wait.
        for (waitMs in listOf(0L, antiBotDelayMs)) {
            if (waitMs > 0) Thread.sleep(waitMs)
            val oldResp = app.get(oldUrl, headers = embedHeaders, cookies = jar)
            merge(oldResp)
            lastCode = oldResp.code
            val oldBody = oldResp.text
            playerBody = if (oldResp.isSuccessful && "$.getJSON" in oldBody) oldBody else {
                app.get(newUrl, headers = embedHeaders, cookies = jar).also { merge(it) }.text
            }
            if (capacityMarkers.any { it in playerBody.lowercase() }) {
                throw CapacityException("WCO's free servers are full. Try again later or use WCO Premium.")
            }
            script = Jsoup.parse(playerBody, iframeDomain)
                .selectFirst("script:containsData(getJSON)")?.data()
            if (script != null) break
        }
        if (script == null) {
            throw ErrorLoadingException(
                "Player page had no video script (HTTP $lastCode): " +
                    playerBody.replace(Regex("\\s+"), " ").take(200)
            )
        }
        val apiPath = script.substringAfter("$.getJSON(\"").substringBefore("\"")
        val requestUrl = iframeDomain + apiPath

        val resText = app.get(
            requestUrl,
            headers = mapOf(
                "User-Agent" to desktopUa,
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to requestUrl,
                "Origin" to iframeDomain,
            ),
            cookies = jar,
        ).text
        val json = JSONObject(resText)
        fun str(key: String): String? = if (json.isNull(key)) null else json.getString(key)

        val server = str("server")?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No server in video response: ${resText.take(200)}")
        var any = false
        listOf(480 to str("enc"), 720 to str("hd"), 1080 to str("fhd")).forEach { (q, token) ->
            if (token.isNullOrBlank()) return@forEach
            any = true
            callback(
                newExtractorLink(name, "$name ${q}p", "$server/getvid?evid=$token", ExtractorLinkType.VIDEO) {
                    this.quality = q
                    this.referer = "$iframeDomain/"
                    this.headers = mapOf("User-Agent" to desktopUa)
                }
            )
        }
        return any
    }

    /** Premium HLS (high quality, soft-sub, multi audio). */
    private suspend fun parsePremiumHls(iframeLink: String, callback: (ExtractorLink) -> Unit): Boolean {
        val body = app.get(iframeLink, headers = siteHeaders).text
        val playlist = Regex("""getRedirectedUrl\("(https://[\w\-/.]+/index\.m3u8)"""").find(body)
            ?.groupValues?.get(1) ?: return false
        M3u8Helper.generateM3u8("$name Premium", playlist, "$iframeLink/").forEach(callback)
        return true
    }
}
