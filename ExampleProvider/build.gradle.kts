
dependencies {
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}

// Plugin version
version = 1

cloudstream {
    description = "Extended streaming providers for CloudStream"
    authors = listOf("bw555280-blip")

    // 0 = Down, 1 = OK, 2 = Slow, 3 = Beta
    status = 3

    tvTypes = listOf(
        "Movie",
        "TvSeries"
    )

    requiresResources = true
    language = "en"

    // Plugin artwork can be added later.
}

android {
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
}
