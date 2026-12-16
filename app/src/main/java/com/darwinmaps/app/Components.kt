package com.darwinmaps.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Apple's system colours, which have their own values for dark mode.
val AppleBlue: Color @Composable get() = adaptive(0xFF007AFF, 0xFF0A84FF)
val AppleGreen: Color @Composable get() = adaptive(0xFF34C759, 0xFF30D158)
val AppleRed: Color @Composable get() = adaptive(0xFFFF3B30, 0xFFFF453A)

@Composable
private fun adaptive(light: Long, dark: Long) = Color(if (isSystemInDarkTheme()) dark else light)

/** The primary label colour. */
@Composable
fun ink(): Color = adaptive(0xFF000000, 0xFFFFFFFF)

/** The secondary label colour. */
@Composable
fun secondaryInk(): Color = adaptive(0x993C3C43, 0x99EBEBF5)

/** The fill behind fields and unselected buttons. */
@Composable
fun fill(): Color = adaptive(0x1F767680, 0x3D767680)

/** Text at Apple's body size unless told otherwise. */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    size: TextUnit = 17.sp,
    weight: FontWeight = FontWeight.Normal,
) {
    BasicText(
        text,
        modifier,
        TextStyle(
            color = if (color == Color.Unspecified) ink() else color,
            fontSize = size,
            fontWeight = weight,
        ),
    )
}

@Composable
fun Icon(
    icon: ImageVector,
    description: String?,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    Image(
        rememberVectorPainter(icon),
        description,
        modifier.size(24.dp),
        colorFilter = ColorFilter.tint(if (color == Color.Unspecified) ink() else color),
    )
}

/** Clickable that shrinks and dims while held, as controls do on iOS. */
fun Modifier.pressable(onClick: () -> Unit, enabled: Boolean = true): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed) 0.93f else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    // Read while drawing, so the animation doesn't recompose anything.
    graphicsLayer {
        alpha = if (pressed) 0.75f else 1f
        scaleX = scale.value
        scaleY = scale.value
    }.clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
}

/** A filled capsule button. A blank [color] gives the grey, secondary kind. */
@Composable
fun CapsuleButton(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val filled = color != Color.Unspecified && enabled
    Box(
        modifier.defaultMinSize(minHeight = 50.dp).clip(PillShape)
            .background(if (filled) color else fill())
            .pressable(onClick, enabled)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                filled -> Color.White
                enabled -> ink()
                else -> secondaryInk()
            },
            weight = FontWeight.SemiBold,
        )
    }
}

/** A choice between a few options, with the chosen one raised. */
@Composable
fun Segmented(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val raised = adaptive(0xFFFFFFFF, 0xFF636366)
    Row(modifier.fillMaxWidth().clip(PillShape).background(fill()).padding(3.dp)) {
        options.forEach { (value, label) ->
            val chosen = value == selected
            Box(
                Modifier.weight(1f).height(36.dp)
                    .then(if (chosen) Modifier.shadow(2.dp, PillShape) else Modifier)
                    .clip(PillShape)
                    .background(if (chosen) raised else Color.Transparent)
                    .pressable({ onSelect(value) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, size = 15.sp, weight = if (chosen) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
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
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = true,
        textStyle = TextStyle(color = ink(), fontSize = 17.sp),
        cursorBrush = SolidColor(AppleBlue),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    BasicText(
                        placeholder,
                        style = TextStyle(color = secondaryInk(), fontSize = 17.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                field()
            }
        },
    )
}

/** A panel that slides up from the bottom over a dimmed map. */
@Composable
fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.25f))
                .pointerInput(onDismiss) { detectTap(onDismiss) },
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding().imePadding().padding(8.dp).fillMaxWidth()
                .glass(SheetShape)
                // Taps on the panel itself must not reach the map or dismiss it.
                .pointerInput(Unit) { detectTap {} }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), size = 22.sp, weight = FontWeight.Bold)
                CloseButton(onDismiss)
            }
            content()
        }
    }
}

@Composable
fun CloseButton(onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(PillShape).background(fill()).pressable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Close, "Close", Modifier.size(18.dp), secondaryInk())
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectTap(onTap: () -> Unit) =
    detectTapGestures { onTap() }

/** The rounded box that fields and list rows are grouped in. */
val GroupShape = RoundedCornerShape(20.dp)

/** Swallows taps, so that they don't reach what is underneath. */
fun Modifier.pressableNothing(): Modifier = pointerInput(Unit) { detectTap {} }
