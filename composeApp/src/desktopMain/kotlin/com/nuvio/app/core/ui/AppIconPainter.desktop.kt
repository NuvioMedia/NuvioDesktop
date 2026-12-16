package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter

@Composable
actual fun appIconPainter(icon: AppIconResource): Painter =
    rememberVectorPainter(
        when (icon) {
            AppIconResource.PlayerPlay -> SolarIcons.PlayFilled
            AppIconResource.PlayerPause -> SolarIcons.PauseFilled
            AppIconResource.PlayerAspectRatio -> SolarIcons.ResizeVideo
            AppIconResource.PlayerSubtitles -> SolarIcons.ClosedCaption
            AppIconResource.PlayerAudioFilled -> SolarIcons.Headphones
            AppIconResource.PlayerSource -> SolarIcons.VideoSwitch
            AppIconResource.PlayerEpisodes -> SolarIcons.VideoClipMultiple
            AppIconResource.LibraryAddPlus -> SolarIcons.StackAdd
        },
    )
