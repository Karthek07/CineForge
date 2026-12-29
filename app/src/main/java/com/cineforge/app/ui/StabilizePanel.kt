package com.cineforge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.StabSettings
import com.cineforge.app.model.VideoClip
import kotlin.math.roundToInt

/** Analyze → Smooth / Locked, smoothness and crop margin. */
@Composable
fun StabilizePanel(vm: EditorViewModel, c: VideoClip) {
    val progress = vm.stabProgress[c.id]
    val st = c.stab
    Column(Modifier.panelScroll().padding(top = 12.dp)) {
        when {
            progress != null -> {
                Text(
                    "Analysing camera motion… ${(progress * 100).roundToInt()}%",
                    fontSize = 13.sp, color = White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                LinearProgressIndicator(
                    progress = { progress },
                    color = White, trackColor = Color(0xFF333333),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                )
                Text(
                    "Every frame is decoded at full quality and tracked. You can keep editing other clips.",
                    fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp),
                )
                Row(Modifier.padding(start = 16.dp, top = 12.dp)) { Pill("Cancel", false) { vm.cancelStab(c.id) } }
            }
            st?.data == null -> {
                Text(
                    "Removes hand shake and jitter. Amarudu tracks the camera motion in every frame, then plans a " +
                        "smooth path that never shows black edges.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp),
                )
                Box(
                    Modifier.padding(horizontal = 20.dp, vertical = 16.dp).fillMaxWidth().height(48.dp)
                        .clip(RoundedCornerShape(14.dp)).background(White).clickable { vm.analyzeStab(c.id) },
                    contentAlignment = Alignment.Center,
                ) { Text("Analyze clip", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Bg) }
            }
            else -> {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ResetOne(st.mode != StabSettings.MODE_OFF || st.horizonLock) { vm.setStab(c.id, st.copy(mode = StabSettings.MODE_OFF, horizonLock = false)) }
                    Pill("Off", st.mode == StabSettings.MODE_OFF) { vm.setStab(c.id, st.copy(mode = StabSettings.MODE_OFF)) }
                    Pill("Smooth", st.mode == StabSettings.MODE_SMOOTH) { vm.setStab(c.id, st.copy(mode = StabSettings.MODE_SMOOTH)) }
                    Pill("Locked", st.mode == StabSettings.MODE_LOCKED) { vm.setStab(c.id, st.copy(mode = StabSettings.MODE_LOCKED)) }
                    Pill("Horizon lock", st.horizonLock) { vm.setStab(c.id, st.copy(horizonLock = !st.horizonLock, mode = if (st.mode == StabSettings.MODE_OFF) StabSettings.MODE_SMOOTH else st.mode)) }
                }
                if (st.horizonLock) Text(
                    "Horizon lock: the horizon stays level even when the camera rolls. The picture zooms in as much as the biggest roll needs.",
                    fontSize = 11.sp, color = White, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
                )
                Text(
                    when (st.mode) {
                        StabSettings.MODE_SMOOTH -> "Keeps your camera move, removes the shake. Higher = gimbal-like glide."
                        StabSettings.MODE_LOCKED -> "Holds the shot still like a tripod, as far as the crop margin allows."
                        else -> "Stabilization is off for this clip (the analysis is kept)."
                    },
                    fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
                )
                if (st.mode == StabSettings.MODE_SMOOTH) {
                    ValueSlider("Smoothness", plainPct(st.strength), st.strength, 0f..1f, default = StabSettings().strength) {
                        vm.setStab(c.id, (vm.selectedClip?.stab ?: st).copy(strength = it))
                    }
                }
                if (st.mode != StabSettings.MODE_OFF) {
                    ValueSlider(
                        "Crop margin", "${(st.crop * 100).roundToInt()}%", st.crop,
                        StabSettings.CROP_MIN..StabSettings.CROP_MAX, default = StabSettings().crop,
                    ) { vm.setStab(c.id, (vm.selectedClip?.stab ?: st).copy(crop = it)) }
                    Text(
                        "More margin = steadier shot, slightly tighter frame.",
                        fontSize = 11.sp, color = Dim, modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Re-analyze", false) { vm.analyzeStab(c.id) }
                    if (vm.stabNeedsReanalysis(c)) {
                        Spacer(Modifier.padding(start = 10.dp))
                        Text("Clip was extended past the analysed part", fontSize = 11.sp, color = White)
                    }
                }
            }
        }
    }
}
