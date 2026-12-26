package com.darwinmaps.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Set to have a part of the screen dark, or light, whatever the phone is. */
val LocalDark = staticCompositionLocalOf<Boolean?> { null }

@Composable
fun isDark(): Boolean = LocalDark.current ?: isSystemInDarkTheme()

@Composable
private fun adaptive(light: Long, dark: Long) = Color(if (isDark()) dark else light)

// Apple's system colours, which have their own values for dark mode.
val AppleBlue: Color @Composable get() = adaptive(0xFF007AFF, 0xFF0A84FF)
val AppleGreen: Color @Composable get() = adaptive(0xFF34C759, 0xFF30D158)
val AppleRed: Color @Composable get() = adaptive(0xFFFF3B30, 0xFFFF453A)

/** The primary label colour. */
@Composable
fun ink(): Color = adaptive(0xFF000000, 0xFFFFFFFF)

/** The secondary label colour. */
@Composable
fun secondaryInk(): Color = adaptive(0x993C3C43, 0x99EBEBF5)

/** The fill behind fields and groups that stand on glass. */
@Composable
fun fill(): Color = adaptive(0x1F767680, 0x3D767680)

/** Behind grouped lists that fill the screen. */
@Composable
fun page(): Color = adaptive(0xFFF2F2F7, 0xFF1C1C1E)

/** The rounded cards that rows stand on. */
@Composable
fun card(): Color = adaptive(0xFFFFFFFF, 0xFF2C2C2E)

@Composable
fun separator(): Color = adaptive(0x333C3C43, 0x52545458)

/** The rounded box that rows are grouped in. */
val GroupShape = RoundedCornerShape(26.dp)
val PillShape = RoundedCornerShape(50)

/** Text at Apple's body size unless told otherwise. */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    size: TextUnit = 17.sp,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Unspecified,
) = Text(AnnotatedString(text), modifier, color, size, weight, lines, align)

@Composable
fun Text(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    size: TextUnit = 17.sp,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Unspecified,
) {
    BasicText(
        text, modifier, type(if (color == Color.Unspecified) ink() else color, size, weight, align),
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

private fun type(
    color: Color, size: TextUnit, weight: FontWeight = FontWeight.Normal, align: TextAlign = TextAlign.Unspecified,
) = TextStyle(
    color = color, fontSize = size, fontWeight = weight, fontFamily = AppFont, letterSpacing = (-0.018).em,
    lineHeight = size * 1.28f, textAlign = align)

@Composable
fun Icon(
    icon: ImageVector,
    description: String?,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    size: Dp = 24.dp,
) {
    Image(
        rememberVectorPainter(icon), description, modifier.size(size),
        colorFilter = ColorFilter.tint(if (color == Color.Unspecified) ink() else color))
}

/** Clickable that shrinks and dims while held, as controls do on iOS. */
fun Modifier.pressable(onClick: () -> Unit, enabled: Boolean = true): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed) 0.95f else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    // Read while drawing, so the animation doesn't recompose anything.
    graphicsLayer {
        alpha = if (pressed) 0.7f else 1f
        scaleX = scale.value
        scaleY = scale.value
    }.clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
}

/** Clickable that turns grey while held, for rows of a list. */
fun Modifier.row(onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    background(if (pressed) fill() else Color.Transparent)
        .clickable(source, indication = null, role = Role.Button, onClick = onClick)
}

/** A filled capsule button. A blank [color] gives the pale kind with blue writing. */
@Composable
fun CapsuleButton(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val filled = color != Color.Unspecified
    Box(
        modifier.pressable(onClick).defaultMinSize(minHeight = 50.dp).clip(PillShape)
            .background(if (filled) color else AppleBlue.copy(alpha = 0.13f)).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (filled) Color.White else AppleBlue, weight = FontWeight.SemiBold)
    }
}

/** A round white button on a sheet, such as the one that closes it. */
@Composable
fun RoundButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.pressable(onClick).size(44.dp).raised(PillShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, size = 25.dp) }
}

/** What stands up from a sheet: white, or grey at night, with a faint shadow. */
@Composable
fun Modifier.raised(shape: RoundedCornerShape): Modifier =
    shadow(3.dp, shape, ambientColor = FAINT, spotColor = FAINT)
        .background(if (isDark()) Color(0xFF3A3A3C) else Color.White, shape).clip(shape)

private val FAINT = Color.Black.copy(alpha = 0.35f)

/** A choice between a few pictures, with the chosen one raised. */
@Composable
fun Segmented(
    options: List<Triple<String, String, ImageVector>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth().height(46.dp).background(fill(), PillShape).padding(2.dp)) {
        val each = maxWidth / options.size
        val at by animateDpAsState(
            each * options.indexOfFirst { it.first == selected }.coerceAtLeast(0), spring(0.8f, 500f), label = "choice")
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(at.roundToPx(), 0) }
            .width(each).fillMaxHeight().raised(PillShape))
        Row {
            options.forEach { (value, label, icon) ->
                Box(
                    Modifier.width(each).fillMaxHeight().pressable({ onSelect(value) }),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, label, size = 26.dp) }
            }
        }
    }
}

/** An on and off switch. */
@Composable
fun Switch(on: Boolean) {
    val at by animateFloatAsState(if (on) 1f else 0f, spring(0.75f, 600f), label = "switch")
    Box(
        Modifier.size(64.dp, 28.dp).background(fill(), PillShape)
            .background(AppleGreen.copy(alpha = at.coerceIn(0f, 1f)), PillShape).padding(2.dp),
    ) {
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset((21.dp * at).roundToPx(), 0) }
            .size(39.dp, 24.dp).shadow(2.dp, PillShape).background(Color.White, PillShape))
    }
}

/** A single-line text field with a placeholder. */
@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    /** The key that finishes the typing, with what was typed. */
    onDone: (String) -> Unit = {},
) {
    // The text lives in here, where the keyboard changes it at once. Handing it out and back for
    // every letter would lose some whenever the phone is too busy to keep up.
    // Not rememberTextFieldState: a list that takes the field off and puts it back, as after a choice,
    // would bring back the old text over a value that has been cleared since.
    val state = remember { TextFieldState(value) }
    // What has been handed out and not yet come back, and what was last handed in. The field can be
    // composed again with the value of a letter ago, which must not take what has been typed since.
    val echoes = remember { mutableListOf<String>() }
    val told = remember { arrayOf(value) }
    val given = remember { arrayOf(value) }
    fun tell(text: String) {
        if (text == told[0]) return
        told[0] = text
        echoes += text
        onValueChange(text)
    }
    val latest by rememberUpdatedState(::tell)
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { latest(it) } }
    SideEffect {
        if (value == given[0]) return@SideEffect
        given[0] = value
        val echo = echoes.indexOf(value)
        if (echo >= 0) {
            echoes.subList(0, echo + 1).clear()
        } else {
            // Changed from outside, as when it is cleared.
            echoes.clear()
            told[0] = value
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    BasicTextField(
        state,
        modifier = modifier,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = type(ink(), 17.sp),
        cursorBrush = SolidColor(AppleBlue),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = {
            val text = state.text.toString()
            tell(text)
            onDone(text)
        },
        decorator = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (state.text.isEmpty()) Text(placeholder, color = secondaryInk(), lines = 1)
                field()
            }
        },
    )
}

/** The name of a section. With [onClick] it has an arrow, and opens all of the section. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier.padding(top = 22.dp, bottom = 8.dp).then(if (onClick == null) Modifier else Modifier.pressable(onClick))
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, size = 20.sp, weight = FontWeight.SemiBold)
        if (onClick != null) Icon(Icons.Chevron, null, color = secondaryInk(), size = 26.dp)
    }
}

/** A white card that rows are grouped on. */
@Composable
fun Group(modifier: Modifier = Modifier, color: Color = card(), content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(GroupShape).background(color), content = content)

@Composable
fun Divider(start: Dp = 16.dp) =
    Box(Modifier.padding(start = start, end = 16.dp).fillMaxWidth().height(0.5.dp).background(separator()))
