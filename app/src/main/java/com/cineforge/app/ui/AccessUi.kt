package com.cineforge.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.cineforge.app.BuildConfigInfo
import com.cineforge.app.access.Access
import com.cineforge.app.access.Person
import com.cineforge.app.access.Updater
import kotlinx.coroutines.delay

private val Edge = Color(0xFF2C2C2C)

/** What somebody sees who is not in yet. */
@Composable
fun AccessGate() {
    val act = LocalContext.current as Activity
    when (Access.stage) {
        Access.Stage.WAITING -> {
            // Opens by itself soon after the owner's yes.
            WhileShown(15_000) { Access.checkNow(quiet = true) }
            Notice(
                { Clock(Modifier.size(36.dp)) }, "Waiting for approval", "Your request was sent. Amarudu opens here as soon as the owner says yes.",
                if (Access.busy) "Checking…" else "Check again", { Access.check() },
            )
        }
        Access.Stage.NO -> Notice(
            { GlyphIcon(Glyph.LOCK, Modifier.size(36.dp)) }, "You don’t have access", "The owner declined or removed this account. Your projects are still saved on this phone.",
            if (Access.busy) "Sending…" else "Ask again", { Access.askAgain() },
        )
        Access.Stage.CHECK -> Notice(
            { Clock(Modifier.size(36.dp)) }, "Connect to the internet", "Amarudu checks your access once a week. Your projects are still saved on this phone.",
            if (Access.busy) "Checking…" else "Check again", { Access.check() },
        )
        else -> SignIn { Access.signIn(act) }
    }
}

@Composable
private fun SignIn(onGoogle: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 24.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Logo(140.dp)
            Text(BuildConfigInfo.APP_NAME.uppercase(), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 8.sp, color = White, modifier = Modifier.padding(start = 8.dp, top = 28.dp))
            Text("Cinematic video and photo editor", fontSize = 15.sp, color = Muted, modifier = Modifier.padding(top = 10.dp))
        }
        Problem()
        BigButton(if (Access.busy) "Signing in…" else "Continue with Google", onGoogle)
        Text(
            "New here? Your request goes to the owner. The app opens once it is approved.", fontSize = 13.sp, lineHeight = 19.sp, color = Muted, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp).widthIn(max = 300.dp).align(Alignment.CenterHorizontally),
        )
    }
}

@Composable
private fun Notice(icon: @Composable () -> Unit, title: String, text: String, button: String, onButton: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 16.dp)) {
        Text(
            BuildConfigInfo.APP_NAME.uppercase(), fontSize = 15.sp, lineHeight = 44.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 4.sp, color = White,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
        )
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(84.dp).clip(CircleShape).background(PanelBg).border(1.dp, Edge, CircleShape), contentAlignment = Alignment.Center) { icon() }
            Text(title, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.ExtraBold, color = White, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 24.dp))
            Text(text, fontSize = 14.sp, lineHeight = 21.sp, color = Muted, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).widthIn(max = 290.dp))
            Row(
                Modifier.padding(top = 28.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(PanelBg).border(1.dp, Edge, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Face(Access.name); Who(Access.name, Access.email, Modifier.weight(1f)) }
        }
        Problem()
        BigButton(button, onButton)
        Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).clickable { Access.signOut() }, contentAlignment = Alignment.Center) {
            Text("Use another account", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Muted)
        }
    }
}

/** The owner's list: who is asking, who is in. */
@Composable
fun PeopleScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    WhileShown(30_000) { Access.loadPeople() }
    val asking = Access.waiting; val inside = Access.people.filter { it.status == "yes" }
    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) { GlyphIcon(Glyph.BACK, Modifier.size(22.dp), strokeWidth = 2.2f) }
            Text("People", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Problem() }
            item { Heading("Asking for access", asking.size) }
            if (asking.isEmpty()) item { Text(if (Access.peopleLoaded) "Nobody is waiting." else "Loading…", fontSize = 13.sp, lineHeight = 19.sp, color = Muted) }
            items(asking, key = { it.uid }) { p ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(PanelBg).border(1.dp, Edge, RoundedCornerShape(18.dp)).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Face(p.name); Who(p.name, "${p.email} · ${ago(p.asked)}", Modifier.weight(1f)) }
                    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SmallButton("Decline", false, Modifier.weight(1f)) { Access.decide(p, false) }
                        SmallButton("Approve", true, Modifier.weight(1f)) { Access.decide(p, true) }
                    }
                }
            }
            item { Box(Modifier.padding(top = 18.dp)) { Heading("Can use the app", inside.size + 1) } }
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(PanelBg).border(1.dp, Edge, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp)) {
                    Row(Modifier.heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically) { Face(Access.name, true); Who("You", "Owner, always has access", Modifier.weight(1f)) }
                    inside.sortedBy { it.name.lowercase() }.forEach { p -> Inside(p) }
                }
            }
        }
    }
}

@Composable
private fun Inside(p: Person) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LineColor))
    Row(Modifier.heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically) {
        Face(p.name); Who(p.name, p.email, Modifier.weight(1f))
        SmallButton("Remove", false, Modifier.padding(start = 10.dp)) { Access.decide(p, false) }
    }
}

/** On the owner's home screen, only while somebody is waiting. */
@Composable
fun RequestCard(modifier: Modifier, onOpen: () -> Unit) {
    if (!Access.owner) return
    WhileShown(60_000) { Access.loadPeople() }
    val w = Access.waiting.map { it.name }
    if (w.isEmpty()) return
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(18.dp)).background(PanelBg).border(1.dp, White, RoundedCornerShape(18.dp)).clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(ChipBg), contentAlignment = Alignment.Center) { GlyphIcon(Glyph.PERSON, Modifier.size(19.dp)) }
        Who(
            if (w.size == 1) "1 person wants access" else "${w.size} people want access",
            when (w.size) { 1 -> "${w[0]} is waiting for you"; 2 -> "${w[0]} and ${w[1]} are waiting for you"; else -> "${w[0]}, ${w[1]} and ${w.size - 2} more are waiting for you" },
            Modifier.weight(1f),
        )
        GlyphIcon(Glyph.RIGHT, Modifier.size(16.dp), color = Muted)
    }
}

/** On the home screen: a new version to install, or (owner) the version on this phone to share with the others. */
@Composable
fun UpdateCard(modifier: Modifier, free: () -> Boolean) {
    if (Access.stage != Access.Stage.IN) return
    val ctx = LocalContext.current
    androidx.compose.runtime.DisposableEffect(Unit) { Updater.free = free; Updater.atHome = true; onDispose { Updater.atHome = false } }
    WhileShown(600_000) { Updater.check(ctx) }
    val offer = Updater.offer; val mine = Updater.mine
    if (offer == null && mine == null) return
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(PanelBg).border(1.dp, White, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 14.dp)) {
        val mb = "${((offer ?: mine)!!.size + 500_000) / 1_000_000} MB"
        if (offer != null) {
            Text("Update ready: ${offer.name}", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = White)
            val line = when (Updater.step) {
                Updater.Step.OFFER -> (if (offer.notes.isBlank()) "" else offer.notes + "\n") + mb
                Updater.Step.LOADING -> if (Updater.offline) "Waiting for internet" else "Downloading ${(Updater.progress * 100).toInt()}% of $mb"
                Updater.Step.CHECKING -> "Checking the file…"
                Updater.Step.READY -> if (Updater.needsAllow) "Android asks once: allow Amarudu to install its updates." else "Amarudu closes for a moment. Your projects stay."
                Updater.Step.INSTALLING -> "Installing. Amarudu closes for a moment, then open it again."
            }
            Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
            if (Updater.step == Updater.Step.LOADING) Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(ChipSel)) {
                Box(Modifier.fillMaxWidth(Updater.progress).height(4.dp).background(White))
            }
            Updater.problem?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = White, modifier = Modifier.padding(top = 8.dp)) }
            when (Updater.step) {
                Updater.Step.OFFER -> SmallButton("Update", true, Modifier.padding(top = 14.dp).fillMaxWidth()) { Updater.start(ctx) }
                Updater.Step.LOADING -> SmallButton("Cancel", false, Modifier.padding(top = 14.dp).fillMaxWidth()) { Updater.cancel(ctx) }
                Updater.Step.READY -> SmallButton(if (Updater.needsAllow) "Allow" else "Install now", true, Modifier.padding(top = 14.dp).fillMaxWidth()) { Updater.start(ctx) }
                else -> Unit
            }
        } else if (mine != null) {
            Text("Version ${mine.name} is on your phone", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = White)
            Text("Only you have it so far.", fontSize = 13.sp, lineHeight = 19.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
            Updater.problem?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = White, modifier = Modifier.padding(top = 8.dp)) }
            SmallButton(if (Updater.sharing) "Sharing…" else "Share with everyone", true, Modifier.padding(top = 14.dp).fillMaxWidth()) { Updater.share() }
        }
    }
}

// ---------- pieces ----------

/** Runs [f] now and every [ms] while this is on the screen and the app is in front. */
@Composable
private fun WhileShown(ms: Long, f: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { f(); delay(ms) } } }
}

@Composable
private fun Problem() {
    val t = Access.problem ?: return
    Text(t, fontSize = 13.sp, lineHeight = 19.sp, color = White, modifier = Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ChipBg).clickable { Access.problem = null }.padding(12.dp))
}

@Composable
private fun Heading(t: String, n: Int) = Row(verticalAlignment = Alignment.Bottom) {
    Text(t, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = White); Text("  $n", fontSize = 13.sp, color = Muted)
}

@Composable
private fun Face(name: String, me: Boolean = false) = Box(Modifier.size(40.dp).clip(CircleShape).background(if (me) White else ChipSel), contentAlignment = Alignment.Center) {
    Text(name.trim().take(1).uppercase().ifEmpty { "?" }, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (me) Bg else White)
}

@Composable
private fun Who(name: String, line: String, modifier: Modifier) = Column(modifier.padding(start = 12.dp)) {
    Text(name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(line, fontSize = 12.sp, lineHeight = 17.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun BigButton(t: String, onClick: () -> Unit) =
    Box(Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(18.dp)).background(White).clickable(enabled = !Access.busy, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(t, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Bg)
    }

@Composable
private fun SmallButton(t: String, white: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val s = RoundedCornerShape(14.dp)
    Box(
        modifier.height(46.dp).clip(s).background(if (white) White else ChipBg).border(1.dp, if (white) White else Color(0xFF3A3A3A), s).clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(t, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (white) Bg else White, maxLines = 1) }
}

@Composable
private fun Clock(modifier: Modifier) = Canvas(modifier) {
    val u = size.width / 24f; val c = Offset(12 * u, 12 * u); val s = Stroke(1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawCircle(White, 8.5f * u, c, style = s)
    drawLine(White, Offset(12 * u, 7 * u), c, 1.8f * u, StrokeCap.Round); drawLine(White, c, Offset(15.2f * u, 14 * u), 1.8f * u, StrokeCap.Round)
}

/** The app's logo, the same drawing as the launcher icon (res/drawable/ic_fg.xml). */
@Composable
private fun Logo(height: Dp) {
    val a = remember { PathParser().parsePathString("M50,15 L82,83 L66,83 L60.4,70 L39.6,70 L34,83 L18,83 Z M44.3,44 L44.3,60 L58.4,52 Z").toPath().apply { fillType = PathFillType.EvenOdd } }
    val left = remember { PathParser().parsePathString("M0,0 L60,0 L44,100 L0,100 Z").toPath() }
    val right = remember { PathParser().parsePathString("M62.6,0 L100,0 L100,100 L46.6,100 Z").toPath() }
    Canvas(Modifier.height(height).size(height * 74f / 78f, height)) {
        scale(size.height / 78f, Offset.Zero) {
            translate(-14f, -9f) {
                clipPath(left) { drawPath(a, White) }
                translate(2.5f, -3.5f) { clipPath(right) { drawPath(a, White) } }
            }
        }
    }
}

private fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 24 * 60 -> "${m / 60} h ago"; m < 48 * 60 -> "yesterday"; else -> "${m / 1440} days ago" }
}
