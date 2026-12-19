package com.nuvio.app.features.downloads

internal expect object DownloadsStorage {
    fun loadQueue(): String?
    fun saveQueue(payload: String?)
    fun freeBytes(): Long
    fun loadLimit(): Int
    fun saveLimit(value: Int)
    fun loadPayload(): String?
    fun savePayload(payload: String)
}
