// Plugin version
version = 1

cloudstream {
    description = "Anime and cartoons from wco.tv"
    authors = listOf("bw555280-blip")

    // 0 = Down, 1 = OK, 2 = Slow, 3 = Beta
    status = 3

    tvTypes = listOf("Anime", "AnimeMovie", "Cartoon")

    requiresResources = false
    language = "en"

    iconUrl = "https://www.google.com/s2/favicons?domain=wco.tv&sz=%size%"
}

android {
    namespace = "com.wcotv"
}
