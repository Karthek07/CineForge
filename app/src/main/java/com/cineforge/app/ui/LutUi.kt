package com.cineforge.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.LutLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val thumbCache = LruCache<String, ImageBitmap>(64)

/** The clip thumbnail through a LUT, computed on the CPU from the same LUT data the GPU uses. */
@Composable
fun rememberLutThumb(thumb: ImageBitmap?, lutId: String?): ImageBitmap? {
    if (thumb == null || lutId == null) return thumb
    val key = "${System.identityHashCode(thumb)}|$lutId"
    var img by remember(key) { mutableStateOf(thumbCache.get(key)) }
    LaunchedEffect(key) {
        if (img != null) return@LaunchedEffect
        img = withContext(Dispatchers.Default) {
            val lut = LutLibrary.get(lutId) ?: return@withContext thumb
            val src = thumb.asAndroidBitmap().let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
            // Small is plenty for a 66 dp card.
            val s = 132f / maxOf(src.width, src.height)
            val b = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true) else src
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            val o = FloatArray(3)
            for (i in px.indices) {
                val c = px[i]
                LutLibrary.applyCpu(lut, ((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f, o)
                px[i] = (0xFF shl 24) or ((o[0] * 255f + 0.5f).toInt() shl 16) or ((o[1] * 255f + 0.5f).toInt() shl 8) or (o[2] * 255f + 0.5f).toInt()
            }
            Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888).asImageBitmap().also { thumbCache.put(key, it) }
        }
    }
    return img ?: thumb
}

@Composable
fun LutThumbCard(lutId: String?, name: String, thumb: ImageBitmap?, selected: Boolean, onClick: () -> Unit) {
    val img = rememberLutThumb(thumb, lutId)
    Column(Modifier.width(66.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(66.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg)
                .border(2.dp, if (selected) White else Color.Transparent, RoundedCornerShape(10.dp)),
        ) {
            if (img != null) {
                Image(
                    img, null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().padding(if (selected) 3.dp else 0.dp).clip(RoundedCornerShape(8.dp)),
                )
            }
        }
        Text(
            name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) White else Muted, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/** Built-in cinematic grades: a film LUT plus film texture, lens and framing, ready to apply. */
class BuiltinPreset(val name: String, val lut: String?, val grade: GradeParams)

val BUILTIN_PRESETS = listOf(
    // Restrained on purpose: a well-made LUT, clarity for texture, a touch of sharpening and only
    // fine grain, so detail survives; diffusion / glow is left for you to add.
    BuiltinPreset("Blockbuster", "cine.tealorange", GradeParams(lutId = "cine.tealorange", clarity = 0.3f, sharpen = 0.12f, grain = 0.05f, vignette = 0.12f, bars = 2.39f)),
    BuiltinPreset("Film print", "film.print", GradeParams(lutId = "film.print", clarity = 0.2f, sharpen = 0.1f, grain = 0.08f, halation = 0.1f)),
    BuiltinPreset("Portrait film", "film.portrait", GradeParams(lutId = "film.portrait", clarity = 0.1f, sharpen = 0.08f, grain = 0.06f)),
    BuiltinPreset("Night city", "film.night800", GradeParams(lutId = "film.night800", clarity = 0.25f, sharpen = 0.1f, halation = 0.3f, grain = 0.08f)),
    BuiltinPreset("Golden hour", "cine.golden", GradeParams(lutId = "cine.golden", clarity = 0.15f, sharpen = 0.08f, bloom = 0.08f, grain = 0.05f)),
    BuiltinPreset("Desert epic", "cine.desert", GradeParams(lutId = "cine.desert", clarity = 0.35f, sharpen = 0.12f, grain = 0.06f, vignette = 0.12f, bars = 2.39f)),
    BuiltinPreset("Moody forest", "cine.forest", GradeParams(lutId = "cine.forest", clarity = 0.3f, sharpen = 0.1f, grain = 0.06f, vignette = 0.18f)),
    BuiltinPreset("Arctic", "cine.arctic", GradeParams(lutId = "cine.arctic", clarity = 0.25f, sharpen = 0.12f)),
    BuiltinPreset("Bleach bypass", "cine.bleach", GradeParams(lutId = "cine.bleach", clarity = 0.4f, sharpen = 0.18f, grain = 0.1f)),
    BuiltinPreset("Day for night", "cine.dayfornight", GradeParams(lutId = "cine.dayfornight", clarity = 0.15f, vignette = 0.25f)),
    BuiltinPreset("Vivid slide", "film.vivid", GradeParams(lutId = "film.vivid", clarity = 0.2f, sharpen = 0.1f)),
    BuiltinPreset("Faded 70s", "cine.faded70s", GradeParams(lutId = "cine.faded70s", clarity = 0.1f, grain = 0.12f, vignette = 0.15f)),
    BuiltinPreset("Code green", "cine.matrix", GradeParams(lutId = "cine.matrix", clarity = 0.3f, sharpen = 0.15f, bars = 2.39f)),
    BuiltinPreset("Noir", "bw.noir", GradeParams(lutId = "bw.noir", clarity = 0.35f, sharpen = 0.12f, grain = 0.12f, vignette = 0.2f, bars = 1.85f)),
    BuiltinPreset("Silver 400", "bw.silver", GradeParams(lutId = "bw.silver", clarity = 0.2f, grain = 0.15f)),
    BuiltinPreset("Clean & crisp", "film.clean", GradeParams(lutId = "film.clean", clarity = 0.3f, sharpen = 0.15f)),
)
