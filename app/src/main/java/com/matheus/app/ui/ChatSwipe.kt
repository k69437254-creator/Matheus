package com.matheus.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Swipe-to-reply wrapper, shared by chat surfaces.
 *
 * Aram's rule: swipe RIGHT only (never left) — reversed at Aram's request.
 * Dragging the content to the right reveals a reply badge on the left edge; releasing past the
 * threshold fires [onReply], releasing below it cancels and the content
 * springs back. Rightward drags are ignored entirely. Vertical
 * scrolling of a surrounding LazyColumn is untouched.
 */
@Composable
fun SwipeToReplyBox(
    onReply: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = with(density) { 56.dp.toPx() }
    val maxPx = with(density) { 76.dp.toPx() }
    val progress = (offsetX.value / thresholdPx).coerceIn(0f, 1f)

    Box(modifier) {
        if (offsetX.value > 0f) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(horizontal = 6.dp)
                    .size(30.dp)
                    .scale(0.6f + 0.4f * progress)
                    .alpha(progress)
                    .background(Color(0xFF10201A), CircleShape)
                    .border(1.dp, Color(0xFF8A7134), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Reply, "رد",
                    tint = Color(0xFFC9A44C), modifier = Modifier.size(16.dp)
                )
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            // Left swipe only: trigger past threshold,
                            // otherwise cancel (spring back, no reply).
                            val triggered = offsetX.value >= thresholdPx
                            scope.launch {
                                offsetX.animateTo(0f, tween(180))
                                if (triggered) onReply()
                            }
                        },
                        onDragCancel = {
                            scope.launch { offsetX.animateTo(0f, tween(180)) }
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        // Right only: leftward movement never moves the
                        // bubble (clamped at 0), right is capped at maxPx.
                        val target = (offsetX.value + dragAmount)
                            .coerceIn(0f, maxPx)
                        scope.launch { offsetX.snapTo(target) }
                    }
                }
        ) {
            content()
        }
    }
}

/** Pure right-only swipe logic (unit-testable without Compose). */
object SwipeReplyLogic {
    /** Clamp a drag offset: right up to [maxPx], left never moves. */
    fun clampOffset(current: Float, dragAmount: Float, maxPx: Float): Float =
        (current + dragAmount).coerceIn(0f, maxPx)

    /** Reply fires only when released at/past the right threshold. */
    fun triggered(offsetX: Float, thresholdPx: Float): Boolean =
        offsetX >= thresholdPx

    fun progress(offsetX: Float, thresholdPx: Float): Float =
        if (thresholdPx <= 0f) 0f else (offsetX / thresholdPx).coerceIn(0f, 1f)
}
