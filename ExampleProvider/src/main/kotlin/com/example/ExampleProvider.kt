
package com.example

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import org.json.JSONObject
import java.net.URLEncoder

class ExampleProvider : MainAPI() {

    override var mainUrl = "https://www.movy.sx"
    override var name = "Movy Extended"
    override var lang = "en"

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    override val hasMainPage = false

    private val tmdbKey =
        "5f39fd16e987a9e3fce30d55cf09b438"

    private val tmdbUrl =
        "https://api.themoviedb.org/3"

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        if (query.isBlank()) return emptyList()

        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")

            val response = app.get(
                "$tmdbUrl/search/multi?api_key=$tmdbKey&query=$encoded&include_adult=false"
            ).text

            val results = JSONObject(response)
                .optJSONArray("results")
                ?: return emptyList()

            val output = mutableListOf<SearchResponse>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue

                val id = item.optInt("id")
                val type = item.optString("media_type")

                if (id <= 0) continue

                val title = when (type) {
                    "movie" -> item.optString("title")
                    "tv" -> item.optString("name")
                    else -> continue
                }

                if (title.isBlank()) continue

                val poster = item.optString("poster_path")
                    .takeIf { it.isNotBlank() }
                    ?.let {
                        "https://image.tmdb.org/t/p/w500$it"
                    }

                val year = when (type) {
                    "movie" -> item.optString("release_date")
                    "tv" -> item.optString("first_air_date")
                    else -> ""
                }.take(4)

                when (type) {
                    "movie" -> {
                        output.add(
                            newMovieSearchResponse(
                                title,
                                "https://www.themoviedb.org/movie/$id",
                                TvType.Movie
                            ) {
                                posterUrl = poster
                                this.year = year.toIntOrNull()
                            }
                        )
                    }

                    "tv" -> {
                        output.add(
                            newTvSeriesSearchResponse(
                                title,
                                "https://www.themoviedb.org/tv/$id",
                                TvType.TvSeries
                            ) {
                                posterUrl = poster
                                this.year = year.toIntOrNull()
                            }
                        )
                    }
                }
            }

            output
        } catch (e: Exception) {
            emptyList()
        }
    }
}
