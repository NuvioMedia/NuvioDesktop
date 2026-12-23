package com.nuvio.app.features.pages

internal expect object PagesStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
}
