@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.graphics.Color
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

fun createPlayerView(context: Context, player: Player): PlayerView =
    PlayerView(context).apply {
        useController = false
        this.player = player
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        setShutterBackgroundColor(Color.BLACK)
        setKeepContentOnPlayerReset(true)
    }
