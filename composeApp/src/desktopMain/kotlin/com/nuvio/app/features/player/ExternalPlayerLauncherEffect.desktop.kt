package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.external_player_failed
import org.jetbrains.compose.resources.getString

@Composable
actual fun rememberExternalPlayerLauncher(
    onResult: (ExternalPlaybackResult?) -> Unit,
): (ExternalPlayerIntentResult.Success) -> Boolean {
    val scope = rememberCoroutineScope()
    val currentResult by rememberUpdatedState(onResult)
    return { intentResult ->
        val process = launchExternalPlayer(intentResult.intent) { result ->
            if (scope.isActive) {
                currentResult(result)
            } else if (result != null) {
                recordExternalPlaybackProgress(result, null)
            }
        }
        process?.onExit()?.thenAccept { finished ->
            scope.launch {
                if (finished.exitValue() in 1..4) {
                    NuvioToastController.show(getString(Res.string.external_player_failed))
                }
            }
        }
        process != null
    }
}
