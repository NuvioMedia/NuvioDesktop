package com.nuvio.app.core.build

internal val appUserAgent: String
    get() = "${AppVersionPolicy.userAgentAppName}/${AppVersionPolicy.displayVersionName.ifBlank { "dev" }}"
