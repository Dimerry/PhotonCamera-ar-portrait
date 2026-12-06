package com.hinnka.mycamera.ui.camera

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** 电子变焦块的固定速度档位；快档保持加入速度按钮前的速度。 */
enum class VideoZoomRockerSpeed(
    val octavesPerSecond: Float,
    @param:StringRes val labelRes: Int
) {
    Slow(octavesPerSecond = 0.15f, labelRes = R.string.video_zoom_speed_slow),
    Medium(octavesPerSecond = 0.30f, labelRes = R.string.video_zoom_speed_medium),
    Fast(octavesPerSecond = 0.55f, labelRes = R.string.video_zoom_speed_fast)
}

/**
 * 电子变焦块：三档（左 / 中 / 右）的胶囊拨杆 + 三档速度按钮，视频拍摄时放在三个镜头图标下方。
 *
 * 交互：
 * - 按住胶囊左半边即进入“左”档，按住右半边即进入“右”档，松手吸附回中间档并停止变焦。
 * - 只有三种状态，档位与按压位置相关，不随拨动幅度改变速度。
 * - 处于左/右档时按固定倍率速度连续变焦，速度由下方的慢/中/快按钮选择；
 *   左档降低焦距、右档增加焦距，且只在当前镜头自身的变焦范围内移动，不切换镜头。
 * - 变焦请求按固定节流间隔下发，避免每帧重建预览请求把相机 HAL 压死。
 * - UI 方向固定在 App 竖屏坐标中，不跟随设备方向自转。
 */
@Composable
internal fun VideoZoomRocker(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    speed: VideoZoomRockerSpeed,
    onSpeedChange: (VideoZoomRockerSpeed) -> Unit,
    onZoomChange: (Float) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val accentColor = AccentColor
    val onAccentColor = OnAccentColor
    val haptic = LocalHapticFeedback.current

    var direction by remember { mutableStateOf(VideoZoomRockerDirection.Idle) }

    val latestZoom by rememberUpdatedState(zoomRatio)
    val latestMinZoom by rememberUpdatedState(minZoom)
    val latestMaxZoom by rememberUpdatedState(maxZoom)
    val latestOnZoomChange by rememberUpdatedState(onZoomChange)

    fun setDirection(newDirection: VideoZoomRockerDirection) {
        if (direction == newDirection) return
        direction = newDirection
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    // 固定速度连续变焦：按固定时间间隔推进，和拨杆偏离中心的距离无关。
    LaunchedEffect(direction, enabled, speed) {
        if (!enabled || direction == VideoZoomRockerDirection.Idle) return@LaunchedEffect
        val logRatePerSecond = direction.logSign * speed.octavesPerSecond * ln(2f)
        PLog.d(TAG, "zoom loop start: direction=$direction, speed=$speed")
        var lastUpdateNanos = System.nanoTime()
        try {
            while (isActive) {
                delay(ZoomUpdateIntervalMillis)
                val now = System.nanoTime()
                val dt = ((now - lastUpdateNanos) / 1_000_000_000f)
                    .coerceIn(0f, MaxZoomUpdateDeltaSeconds)
                lastUpdateNanos = now
                if (dt <= 0f) continue
                val current = latestZoom
                val next = (current * exp(logRatePerSecond * dt))
                    .coerceIn(latestMinZoom, latestMaxZoom)
                if (abs(next - current) > ZoomChangeEpsilon) {
                    latestOnZoomChange(next)
                }
            }
        } finally {
            PLog.d(TAG, "zoom loop stop")
        }
    }

    // 相机不可用或禁止调焦时立即回中并停止变焦。
    LaunchedEffect(enabled) {
        if (!enabled) {
            direction = VideoZoomRockerDirection.Idle
        }
    }

    val thumbFraction by animateFloatAsState(
        targetValue = direction.fraction,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "videoZoomRockerThumb"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (direction == VideoZoomRockerDirection.Idle) {
            Color.White.copy(alpha = 0.92f)
        } else {
            accentColor
        },
        animationSpec = tween(durationMillis = 110),
        label = "videoZoomRockerThumbColor"
    )
    val thumbContentColor = if (direction == VideoZoomRockerDirection.Idle) {
        Color.Black.copy(alpha = 0.65f)
    } else {
        onAccentColor
    }

    val rockerDescription = stringResource(R.string.video_zoom_rocker)
    val directionDescription = stringResource(
        when (direction) {
            VideoZoomRockerDirection.Wide -> R.string.video_zoom_rocker_state_wide
            VideoZoomRockerDirection.Idle -> R.string.video_zoom_rocker_state_idle
            VideoZoomRockerDirection.Tele -> R.string.video_zoom_rocker_state_tele
        }
    )
    val borderColor = Color.White.copy(alpha = if (enabled) 0.22f else 0.1f)
    val trackShape = RoundedCornerShape(percent = 50)

    Column(
        modifier = modifier.alpha(if (enabled) 1f else 0.35f),
        verticalArrangement = Arrangement.spacedBy(VideoZoomSpeedRowSpacing)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(VideoZoomRockerHeight)
                .clip(trackShape)
                .background(Color.Black.copy(alpha = 0.36f))
                .border(1.dp, borderColor, trackShape)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    val centerDeadZone = 6.dp.toPx()
                    // 以胶囊中心为界：偏左即左档、偏右即右档，只有三种状态。
                    fun directionAt(x: Float): VideoZoomRockerDirection {
                        val center = size.width / 2f
                        return when {
                            x < center - centerDeadZone -> VideoZoomRockerDirection.Wide
                            x > center + centerDeadZone -> VideoZoomRockerDirection.Tele
                            else -> VideoZoomRockerDirection.Idle
                        }
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        setDirection(directionAt(down.position.x))
                        try {
                            var pointerPressed = true
                            while (pointerPressed) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: break
                                if (change.pressed) {
                                    change.consume()
                                    setDirection(directionAt(change.position.x))
                                } else {
                                    change.consume()
                                    pointerPressed = false
                                }
                            }
                        } finally {
                            setDirection(VideoZoomRockerDirection.Idle)
                        }
                    }
                }
                .semantics {
                    contentDescription = rockerDescription
                    stateDescription = directionDescription
                }
        ) {
            val thumbWidth = RockerThumbWidth
            val thumbHeight = RockerThumbHeight
            // 三个吸附位置：左端、中心、右端；拨杆按状态整体吸附，不做连续跟手。
            val centerOffset = (maxWidth - thumbWidth) * 0.5f
            val maxOffset = (centerOffset - RockerThumbEndInset).coerceAtLeast(0.dp)
            val thumbOffset = centerOffset + maxOffset * thumbFraction

            // 中间档的定位刻线：胶囊中心一条短竖线，提示三档结构。
            Canvas(Modifier.matchParentSize()) {
                val centerX = size.width / 2f
                val tickHalf = 3.dp.toPx()
                val tickColor = Color.White.copy(alpha = 0.22f)
                drawLine(
                    color = tickColor,
                    start = Offset(centerX, size.height / 2f - tickHalf),
                    end = Offset(centerX, size.height / 2f + tickHalf),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = thumbOffset)
                    .size(thumbWidth, thumbHeight)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(thumbColor),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.size(14.dp)) {
                    val strokeWidth = 1.7.dp.toPx()
                    val halfHeight = 3.dp.toPx()
                    val chevronDepth = 4.dp.toPx()
                    val stroke = Stroke(
                        width = strokeWidth,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )

                    fun chevron(tipX: Float, pointsLeft: Boolean) {
                        val tailX = if (pointsLeft) tipX + chevronDepth else tipX - chevronDepth
                        val path = Path().apply {
                            moveTo(tailX, center.y - halfHeight)
                            lineTo(tipX, center.y)
                            lineTo(tailX, center.y + halfHeight)
                        }
                        drawPath(path = path, color = thumbContentColor, style = stroke)
                    }

                    when (direction) {
                        VideoZoomRockerDirection.Wide -> {
                            chevron(center.x - 1.dp.toPx(), pointsLeft = true)
                            chevron(center.x - 5.dp.toPx(), pointsLeft = true)
                        }

                        VideoZoomRockerDirection.Tele -> {
                            chevron(center.x + 1.dp.toPx(), pointsLeft = false)
                            chevron(center.x + 5.dp.toPx(), pointsLeft = false)
                        }

                        VideoZoomRockerDirection.Idle -> {
                            // 中间档显示握把横线，表示待命。
                            drawLine(
                                color = thumbContentColor,
                                start = Offset(center.x - halfHeight, center.y),
                                end = Offset(center.x + halfHeight, center.y),
                                strokeWidth = strokeWidth,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }
        }

        VideoZoomRockerSpeedRow(
            speed = speed,
            onSpeedChange = onSpeedChange,
            enabled = enabled
        )
    }
}

@Composable
private fun VideoZoomRockerSpeedRow(
    speed: VideoZoomRockerSpeed,
    onSpeedChange: (VideoZoomRockerSpeed) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val accentColor = AccentColor
    val onAccentColor = OnAccentColor
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(VideoZoomSpeedRowHeight),
        horizontalArrangement = Arrangement.spacedBy(VideoZoomSpeedRowSpacing)
    ) {
        VideoZoomRockerSpeed.entries.forEach { option ->
            val selected = option == speed
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(VideoZoomSpeedRowHeight)
                    .pointerInput(enabled, option) {
                        if (!enabled) return@pointerInput
                        detectTapGestures {
                            if (option != speed) {
                                onSpeedChange(option)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(VideoZoomSpeedCircleSize)
                        .clip(CircleShape)
                        .background(
                            if (selected) accentColor else Color.White.copy(alpha = 0.14f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(option.labelRes),
                        color = if (selected) onAccentColor else Color.White.copy(alpha = 0.82f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private enum class VideoZoomRockerDirection(val fraction: Float, val logSign: Float) {
    Wide(fraction = -1f, logSign = -1f),
    Idle(fraction = 0f, logSign = 0f),
    Tele(fraction = 1f, logSign = 1f)
}

internal val VideoZoomRockerHeight = 28.dp
internal val VideoZoomSpeedRowHeight = 36.dp
internal val VideoZoomSpeedCircleSize = 36.dp
internal val VideoZoomSpeedRowSpacing = 6.dp
internal val VideoZoomRockerTotalHeight =
    VideoZoomRockerHeight + VideoZoomSpeedRowSpacing + VideoZoomSpeedRowHeight
private val RockerThumbWidth = 34.dp
private val RockerThumbHeight = 22.dp
private val RockerThumbEndInset = 2.dp

private const val TAG = "VideoZoomRocker"

/** 变焦请求节流间隔：约 25 次/秒，兼顾顺滑与避免逐帧 setRepeatingRequest 压垮相机 HAL。 */
private const val ZoomUpdateIntervalMillis = 40L
private const val MaxZoomUpdateDeltaSeconds = 0.2f
private const val ZoomChangeEpsilon = 0.00001f
