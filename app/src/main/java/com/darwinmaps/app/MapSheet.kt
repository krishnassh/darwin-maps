package com.darwinmaps.app

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Where a sheet rests: nearly put away, over half of the map, or over all of it. */
enum class Stop { Low, Middle, Full }

/** How far up a sheet is. Heights are in pixels from the bottom of the screen. */
@Stable
class SheetState(private val scope: CoroutineScope) {
    var height by mutableFloatStateOf(0f)
        private set
    /** Where it rests, or is on its way to. */
    var stop by mutableStateOf(Stop.Middle)
        private set
    // What is on the sheet is as tall as the highest of these, and must hear when they change.
    private var stops by mutableStateOf<Map<Stop, Float>>(emptyMap())
    private var motion: Job? = null

    /** Sets where it can rest. If where it is changes, it moves there. */
    fun rest(at: Map<Stop, Float>) {
        if (at == stops) return
        stops = at
        if (stop !in at) stop = if (Stop.Middle in at) Stop.Middle else at.keys.first()
        go(stop)
    }

    fun of(stop: Stop): Float = stops[stop] ?: stops.values.maxOrNull() ?: 0f

    /** Between two stops: 0 at or below the first, 1 at or above the second. */
    fun between(from: Stop, to: Stop): Float {
        val a = stops[from] ?: return if (from == Stop.Low) 1f else 0f
        val b = stops[to] ?: return if (from == Stop.Low) 1f else 0f
        return if (b <= a) 1f else ((height - a) / (b - a)).coerceIn(0f, 1f)
    }

    fun go(to: Stop, velocity: Float = 0f) {
        val target = stops[to]
        stop = to
        if (target == null) return
        motion?.cancel()
        motion = scope.launch {
            val most = maxOf(height, stops.values.max())
            // Past the top there is nothing more of the sheet to show.
            animate(height, target, velocity, spring(dampingRatio = 0.9f, stiffness = 380f)) { now, _ ->
                height = minOf(now, most)
            }
        }
    }

    /** Follows the finger up by [up] pixels. Returns how much of that it could do. */
    fun drag(up: Float): Float {
        motion?.cancel()
        val before = height
        height = (height + up).coerceIn(stops.values.minOrNull() ?: 0f, maxOf(before, stops.values.maxOrNull() ?: 0f))
        return height - before
    }

    /** Let go of while moving up at [velocity]: comes to rest where that would take it. */
    fun settle(velocity: Float) {
        val aim = height + velocity * 0.18f
        stops.minByOrNull { abs(it.value - aim) }?.let { go(it.key, velocity) }
    }

    val resting get() = stops.values.any { abs(it - height) < 1f }

    /** Pulling a list moves the sheet first, until it is all the way up. */
    val scrolling = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0 && source == NestedScrollSource.UserInput) Offset(0f, -drag(-available.y))
            else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, -drag(-available.y))
            else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (resting) {
                // The list may have carried it here by itself, and it must know that this is where it rests.
                stops.minByOrNull { abs(it.value - height) }?.let { stop = it.key }
                return Velocity.Zero
            }
            settle(-available.y)
            return available
        }
    }
}

val SHEET_MARGIN = 20.dp

/** The sheet that something is on, if any. */
val LocalSheet = staticCompositionLocalOf<SheetState?> { null }

/** Keeps to the glass, which is narrower while the sheet is low. */
@Composable
fun Modifier.withinSheet(): Modifier {
    val sheet = LocalSheet.current ?: return this
    return layout { it, room ->
        val side = lerp(SHEET_MARGIN - 6.dp, 0.dp, sheet.between(Stop.Low, Stop.Middle)).roundToPx()
        val inner = it.measure(room.copy(
            minWidth = (room.minWidth - 2 * side).coerceAtLeast(0), maxWidth = (room.maxWidth - 2 * side).coerceAtLeast(0)))
        layout(inner.width + 2 * side, inner.height) { inner.place(side, 0) }
    }
}

/** Fades what scrolls away under the head of a sheet, rather than cutting through the writing. */
fun Modifier.fadeTop(scrolled: () -> Boolean) = graphicsLayer {
    compositingStrategy = if (scrolled()) CompositingStrategy.Offscreen else CompositingStrategy.Auto
}.drawWithContent {
    drawContent()
    if (scrolled()) {
        val deep = 18.dp.toPx()
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = deep),
            size = Size(size.width, deep), blendMode = BlendMode.DstIn)
    }
}

/** Where the edges of a sheet are, in pixels, and how round its corners. */
private class Edges(val side: Float, val top: Float, val bottom: Float, val round: Float, val lowRound: Float)

/**
 * A sheet over the map. Low down it floats as a small bar; pulled up it widens until it meets
 * the edges of the screen, turning from glass to solid. [width] is unset to fill the screen.
 */
@Composable
fun MapSheet(
    state: SheetState, bottom: Dp, width: Dp,
    /** How far up any sheet may come. What is on it is laid out in this much, however low it stops. */
    room: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val glass = glassTint()
    val solid = page()
    val cover = glassCover()
    val aside = width != Dp.Unspecified
    val density = LocalDensity.current
    // Beside the map it stays a card, however tall.
    fun full() = if (aside) 0f else state.between(Stop.Middle, Stop.Full)
    fun Density.edges(height: Float): Edges {
        val up = state.between(Stop.Low, Stop.Middle)
        val full = full()
        val gap = lerp(lerp(bottom.toPx(), 6.dp.toPx(), up), 0f, full)
        val top = height - state.height
        val round = lerp(28.dp.toPx(), 38.dp.toPx(), up)
        return Edges(
            lerp(lerp(SHEET_MARGIN.toPx(), 6.dp.toPx(), up), 0f, full), top, maxOf(top, height - gap), round, round * (1 - full))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight
        val span = Modifier.fillMaxHeight().then(if (aside) Modifier.width(width) else Modifier.fillMaxWidth())
        Box(span) {
            Box(Modifier.layout { it, room ->
                val e = edges(room.maxHeight.toFloat())
                val pane = it.measure(Constraints.fixed(
                    (room.maxWidth - 2 * e.side.roundToInt()).coerceAtLeast(0), (e.bottom - e.top).roundToInt().coerceAtLeast(0)))
                layout(room.maxWidth, room.maxHeight) { pane.place(e.side.roundToInt(), e.top.roundToInt()) }
            }.glass(
                shape = {
                    with(density) { edges(0f) }.let { RoundedCornerShape(it.round, it.round, it.lowRound, it.lowRound) }
                },
                alpha = { 1f },
                tint = { lerp(glass, solid, full()) },
                cover = { lerp(cover, 1f, (full() * 1.4f).coerceAtMost(1f)) },
            ))
        }
        Box(
            span.drawWithCache {
                val path = Path()
                onDrawWithContent {
                    val e = edges(size.height)
                    path.rewind()
                    path.addRoundRect(RoundRect(
                        e.side, e.top, size.width - e.side, e.bottom, CornerRadius(e.round), CornerRadius(e.round),
                        CornerRadius(e.lowRound), CornerRadius(e.lowRound)))
                    clipPath(path) { this@onDrawWithContent.drawContent() }
                }
            },
        ) {
            Column(
                Modifier.fillMaxWidth().height(room.coerceIn(1.dp, maxOf(tall, 1.dp)))
                    .offset { IntOffset(0, (tall.toPx() - state.height).roundToInt()) }
                    .nestedScroll(state.scrolling)
                    .draggable(
                        rememberDraggableState { state.drag(-it) }, Orientation.Vertical,
                        onDragStopped = { state.settle(-it) }),
            ) {
                CompositionLocalProvider(LocalSheet provides state, LocalOverscrollFactory provides null) { content() }
            }
            Box(
                Modifier.align(Alignment.TopCenter)
                    .offset { IntOffset(0, (tall.toPx() - state.height + 6.dp.toPx()).roundToInt()) }
                    .graphicsLayer { alpha = state.between(Stop.Low, Stop.Middle) }
                    .size(48.dp, 5.dp).background(secondaryInk().copy(alpha = 0.35f), PillShape),
            )
        }
    }
}
