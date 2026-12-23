package com.nuvio.app.features.following

internal expect object FollowingStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
}
