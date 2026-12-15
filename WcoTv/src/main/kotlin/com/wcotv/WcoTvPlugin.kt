package com.wcotv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class WcoTvPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(WcoTvProvider())
    }
}
