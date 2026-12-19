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
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * WhatsApp-style swipe-to-reply wrapper, shared by chat surfaces.
 *
 * Dragging the content horizontally (either direction, so it feels
 * natural in RTL and LTR alike) reveals a reply badge behind it;
 * releasing past the threshold fires [onReply] and the content springs
 * back. Vertical scrolling of a surrounding LazyColumn is untouched:
 * the horizontal drag detector only claims clearly-horizontal moves.
 *
 * Adoption note for the assistant chat (MatheuxUi.kt, owned by another
 * worker): wrap each ChatBubble row in SwipeToReplyBox(onReply = { … })
 * and render the quoted message above the composer — no other change
 * is needed; the workshop chat already uses it this way.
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
    val progress = (abs(offsetX.value) / thresholdPx).coerceIn(0f, 1f)

    Box(modifier) {
        if (offsetX.value != 0f) {
            Box(
                Modifier
                    .align(
                        if (offsetX.value > 0f) Alignment.CenterStart
                        else Alignment.CenterEnd
                    )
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
                            val triggered = abs(offsetX.value) >= thresholdPx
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
                        val target = (offsetX.value + dragAmount)
                            .coerceIn(-maxPx, maxPx)
                        scope.launch { offsetX.snapTo(target) }
                    }
                }
        ) {
            content()
        }
    }
}
