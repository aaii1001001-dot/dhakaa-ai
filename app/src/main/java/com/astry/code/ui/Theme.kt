package com.astry.code.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astry.code.R
import com.astry.code.data.Agent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Ink = Color(0xFFF1F1F4)
val Dim = Color(0xFFA0A1AB)
val Faint = Color(0xFF82838E)
val Card = Color(0xFF1B1B1F)
val CardHigh = Color(0xFF28282D)
val Line = Color(0xFF34353C)
val Pearl = Color(0xFFE9E9E6)
val Ice = Color(0xFFC9D2FF)
val Red = Color(0xFFFF6B61)

val Plex = FontFamily(Font(R.font.plex_regular), Font(R.font.plex_medium, FontWeight.Medium), Font(R.font.plex_semibold, FontWeight.SemiBold))

@Composable
fun AstryTheme(textScale: Float = 1f, content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    MaterialTheme(darkColorScheme(primary = Pearl, onPrimary = Color.Black, background = Color.Black, surface = Card, surfaceContainerHigh = Card, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Dim, secondary = Ice, error = Red)) {
        // The interface is Arabic whatever the phone's language is, so its direction is fixed as well.
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Rtl,
            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, d.fontScale * textScale),
            LocalContentColor provides Ink,
            LocalTextSelectionColors provides TextSelectionColors(Ice, Ice.copy(alpha = .3f)),
            LocalTextStyle provides TextStyle(fontFamily = Plex, color = Ink, fontSize = 15.sp, lineHeight = 24.sp, textDirection = TextDirection.Content),
            content = content,
        )
    }
}

@Composable
fun Logo(size: Dp, modifier: Modifier = Modifier, breathing: Boolean = false) {
    var m = modifier.size(size)
    if (breathing) {
        val t = rememberInfiniteTransition(label = "logo")
        val v by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1300), RepeatMode.Reverse), label = "breath")
        // Read inside graphicsLayer: only the layer is redrawn, nothing recomposes per frame.
        m = m.graphicsLayer { alpha = .55f + .45f * v; val s = .96f + .06f * v; scaleX = s; scaleY = s }
    }
    Image(painterResource(R.drawable.astry_logo), null, m)
}

private val AVATARS = mapOf(
    "morphy" to R.drawable.agent_morphy, "hermes" to R.drawable.agent_hermes, "build" to R.drawable.agent_build, "explore" to R.drawable.agent_explore,
    "general" to R.drawable.agent_general, "coder" to R.drawable.agent_coder, "plan" to R.drawable.agent_plan, "debug" to R.drawable.agent_debug,
    "review" to R.drawable.agent_review, "test" to R.drawable.agent_test, "simplify" to R.drawable.agent_simplify, "research" to R.drawable.agent_research,
    "writer" to R.drawable.agent_writer, "design" to R.drawable.agent_design, "summary" to R.drawable.agent_summary, "files" to R.drawable.agent_files,
)

@Composable
fun Avatar(a: Agent, size: Dp) {
    val m = Modifier.size(size).clip(CircleShape).border(1.dp, Color(0x55FFFFFF), CircleShape)
    val res = AVATARS[a.id]
    when {
        a.avatar != null -> FileImage(a.avatar, m)
        res != null -> Image(painterResource(res), null, m, contentScale = ContentScale.Crop)
        else -> Box(m.background(CardHigh), Alignment.Center) { Text(a.name.take(1), fontSize = (size.value * .42f).sp, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
fun FileImage(path: String, modifier: Modifier) {
    val bmp by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() }
    }
    bmp?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) } ?: Box(modifier.background(CardHigh))
}

@Composable
fun RoundBtn(icon: ImageVector, label: String, modifier: Modifier = Modifier, bg: Color = Color.Transparent, tint: Color = Ink, size: Dp = 48.dp, inner: Dp = size, iconSize: Dp = 22.dp, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.size(size).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick), Alignment.Center) {
        Box(Modifier.size(inner).background(bg, CircleShape), Alignment.Center) { Icon(icon, label, Modifier.size(iconSize), tint = if (enabled) tint else Faint) }
    }
}

@Composable
fun PillBtn(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, solid: Boolean = true, color: Color = if (solid) Pearl else CardHigh, enabled: Boolean = true, onClick: () -> Unit) {
    val fg = if (!enabled) Faint else if (color == Pearl || color == Red) Color.Black else Ink
    Row(
        modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (enabled) color else Card).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = fg)
        Text(text, color = fg, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** The dark glass capsule used by the bottom bar and the drawer. */
fun Modifier.glass() = clip(CircleShape).background(Brush.horizontalGradient(listOf(Color(0xFF17171A), Color(0xFF2E2E33), Color(0xFF17171A)))).border(1.dp, Line, CircleShape)

@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp)) {
        RoundBtn(Icons.AutoMirrored.Rounded.ArrowBack, "رجوع", Modifier.align(Alignment.CenterStart), bg = Card, inner = 42.dp, onClick = onBack)
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 104.dp).semantics { heading() }, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Row(Modifier.align(Alignment.CenterEnd)) { actions() }
    }
}

@Composable
fun Section(title: String) = Text(title, Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp), color = Dim, fontSize = 13.sp)

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card), content = content)

@Composable
fun RowItem(title: String, sub: String? = null, icon: ImageVector? = null, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = Ink)
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, color = Dim, fontSize = 13.sp, lineHeight = 20.sp)
        }
        trailing?.invoke()
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, single: Boolean = true, minHeight: Dp = 52.dp, keyboard: KeyboardOptions = KeyboardOptions.Default, transform: VisualTransformation = VisualTransformation.None, style: TextStyle = LocalTextStyle.current, leading: ImageVector? = null) {
    BasicTextField(
        value, onChange, modifier.fillMaxWidth(), singleLine = single, textStyle = style.copy(textDirection = TextDirection.ContentOrRtl), cursorBrush = SolidColor(Ink), keyboardOptions = keyboard, visualTransformation = transform,
        decorationBox = { inner ->
            Row(Modifier.heightIn(min = minHeight).background(CardHigh, RoundedCornerShape(16.dp)).padding(PaddingValues(16.dp, 12.dp)), verticalAlignment = if (single) Alignment.CenterVertically else Alignment.Top) {
                if (leading != null) Icon(leading, null, Modifier.padding(end = 10.dp).size(20.dp), tint = Dim)
                Box(Modifier.weight(1f)) { if (value.isEmpty()) Text(hint, color = Dim, style = style.copy(color = Dim)); inner() }
            }
        },
    )
}

@Composable
fun Dialog(title: String, onDismiss: () -> Unit, confirm: String, danger: Boolean = false, onConfirm: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismiss) {
        Column(Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(26.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(26.dp)).padding(20.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            content()
            Row(Modifier.padding(top = 18.dp), androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                PillBtn(confirm, Modifier.weight(1f), color = if (danger) Red else Pearl, onClick = onConfirm)
                PillBtn("إلغاء", Modifier.weight(1f), solid = false, onClick = onDismiss)
            }
        }
    }
}
