package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioStreamMode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun NuvioEngine.prepareDownloadStream(
    request: P2pStreamRequest,
    knownTorrentIds: MutableSet<String>,
    defaultTrackers: List<String>,
): P2pDownloadStream {
    val torrentHash = canonicalP2pInfoHash(request.infoHash)
    val torrentId = if (torrentHash in knownTorrentIds) {
        torrentHash
    } else {
        withP2pMetadataTimeout {
            addMagnet(buildP2pMagnetUri(request.infoHash, (defaultTrackers + request.trackers).distinct()))
        }.also { knownTorrentIds += it }
    }
    val stream = withContext(NonCancellable) {
        prepareStream(
            torrentId = torrentId,
            fileIndex = request.fileIdx,
            filenameHint = request.filename,
            mode = NuvioStreamMode.DOWNLOAD,
        )
    }
    return P2pDownloadStream(id = stream.id, url = stream.url)
}

internal suspend fun NuvioEngine.readDownloadStats(streamId: String): P2pDownloadStreamStats {
    val stats = currentStreamStats(streamId)
    return P2pDownloadStreamStats(
        connectedPeers = stats.connectedPeers,
        connectedSeeds = stats.connectedSeeds,
        downloadRateBytesPerSecond = stats.downloadRateBytesPerSecond,
    )
}
