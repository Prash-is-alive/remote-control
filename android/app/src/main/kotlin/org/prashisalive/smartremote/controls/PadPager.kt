package org.prashisalive.smartremote.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.app.RemoteModel
import org.prashisalive.smartremote.support.Haptics
import org.prashisalive.smartremote.support.Theme
import kotlin.math.roundToInt

/** How the pager shows that there are two pads. */
enum class PagerNavigation {
    /** Page dots above the pads and a corner button on each pad (phone portrait). */
    DotsAbove,

    /** Only the corner buttons, so the pads can use the full height (phone landscape). */
    CornerButtons,
}

private const val PAGE_COUNT = 2
private val PageGap = 16.dp

/**
 * The two pads (touchpad, arrow pad) side by side, one visible at a time (port of `PadPager.swift`).
 *
 * The touchpad keeps every touch for itself, so pages switch with the corner button on each pad (plus page dots in
 * portrait), or a horizontal swipe on the arrow pad. The swipe tracks the finger 1:1, rubber-bands past the last
 * page, and on release projects the flick's momentum to pick the page, then hands its velocity to a critically
 * damped spring. The page is remembered in `settings.page`.
 */
@Composable
fun PadPager(model: RemoteModel, navigation: PagerNavigation, modifier: Modifier = Modifier) {
    val page = model.settings.page.coerceIn(0, PAGE_COUNT - 1)
    when (navigation) {
        PagerNavigation.DotsAbove -> Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PageDots(page) { target -> model.settings.page = target; Haptics.tick() }
            Pages(model, Modifier.weight(1f))
        }
        PagerNavigation.CornerButtons -> Pages(model, modifier)
    }
}

@Composable
private fun Pages(model: RemoteModel, modifier: Modifier) {
    val reduceMotion = rememberReduceMotion()
    val scope = rememberCoroutineScope()
    val gapPx = with(LocalDensity.current) { PageGap.toPx() }
    // Horizontal position of the first page, in px (0 on page 0, -(width + gap) on page 1).
    val position = remember { Animatable(0f) }
    val page = model.settings.page.coerceIn(0, PAGE_COUNT - 1)

    BoxWithConstraints(modifier.clipToBounds()) {
        val widthPx = constraints.maxWidth.toFloat()
        val stride = widthPx + gapPx
        fun restingFor(index: Int) = -index * stride

        // Page changed elsewhere (the dots, a restored setting) or the size changed: settle there. A page change from
        // go() is already animating with the flick's velocity, so it's left alone.
        LaunchedEffect(page, stride) {
            val target = restingFor(page)
            if (!position.isRunning && position.value != target) {
                position.animateTo(
                    target,
                    if (reduceMotion) tween(200) else spring(dampingRatio = 1f, stiffness = stiffnessFor(0.38f)),
                )
            }
        }

        fun go(index: Int, velocity: Float = 0f) {
            if (index != page) Haptics.tick()
            model.settings.page = index
            scope.launch {
                position.animateTo(
                    restingFor(index),
                    if (reduceMotion) tween(200) else spring(dampingRatio = 1f, stiffness = stiffnessFor(0.38f)),
                    initialVelocity = velocity,
                )
            }
        }

        fun swipe(event: PadSwipe) {
            when (event) {
                is PadSwipe.Changed -> {
                    // Past the first or last page: resist, the further the less it follows.
                    val atStart = page == 0 && event.dx > 0
                    val atEnd = page == PAGE_COUNT - 1 && event.dx < 0
                    val drag = if (atStart || atEnd) rubberband(event.dx, widthPx) else event.dx
                    scope.launch { position.snapTo(restingFor(page) + drag) }
                }
                is PadSwipe.Ended -> {
                    val projected = event.dx + project(event.velocity)
                    var target = page
                    if (projected < -widthPx / 2) target = minOf(page + 1, PAGE_COUNT - 1)
                    if (projected > widthPx / 2) target = maxOf(page - 1, 0)
                    go(target, event.velocity)
                }
            }
        }

        TouchpadCard(
            model,
            showsPageButton = true,
            onPageButton = { go(1) },
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(position.value.roundToInt(), 0) },
        )
        DPad(
            model,
            showsPageButton = true,
            onPageButton = { go(0) },
            onSwipe = ::swipe,
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset((position.value + stride).roundToInt(), 0) },
        )
    }
}

/** Where a flick would come to rest (Apple's projection, deceleration rate 0.998). Velocity in px/s. */
private fun project(velocity: Float, rate: Float = 0.998f): Float = (velocity / 1000f) * rate / (1 - rate)

@Composable
private fun PageDots(page: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        repeat(PAGE_COUNT) { index ->
            val selected = index == page
            val color by animateColorAsState(if (selected) Color(0xFFB9B9BD) else Theme.faint, Theme.pressSpring(), label = "dot")
            val scale by animateFloatAsState(if (selected) 1.25f else 1f, Theme.pressSpring(), label = "dotScale")
            Box(
                Modifier
                    .height(30.dp)
                    .clickable(
                        remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClickLabel = null,
                    ) { if (!selected) onSelect(index) }
                    .semantics { this.selected = selected }
                    .describe(if (index == 0) "Touchpad" else "Arrow pad")
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(9.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .background(color, CircleShape),
                )
            }
        }
    }
}
