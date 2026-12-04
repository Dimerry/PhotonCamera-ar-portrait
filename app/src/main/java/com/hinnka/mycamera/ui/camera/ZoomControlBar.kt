package com.hinnka.mycamera.ui.camera

import com.hinnka.mycamera.ui.prefs.preferenceValue
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * 显示模式：变焦倍率 or 35mm等效焦距
 *
 * 横向/纵向焦距条都固定为 35mm 等效焦距（mm）显示，此枚举只保留给旧偏好数据。
 */
enum class ZoomDisplayMode {
    ZOOM_RATIO,      // 显示 0.6x, 1x, 2x 等
    FOCAL_LENGTH;    // 显示 35mm, 50mm, 85mm 等

    fun next(): ZoomDisplayMode {
        return if (this == ZOOM_RATIO) FOCAL_LENGTH else ZOOM_RATIO
    }

    companion object {
        fun fromPersistedName(name: String?): ZoomDisplayMode {
            return entries.firstOrNull { it.name == name } ?: FOCAL_LENGTH
        }
    }
}

private val ZoomBarHeight = 48.dp
private val ZoomBarTrackHeight = 30.dp
private val ZoomBarReadoutHeight = 18.dp
private const val ZoomDragSensitivity = 0.0045f
private const val ZoomBarHoldMs = 2000L

private enum class LensKind {
    ULTRA_WIDE,
    STANDARD,
    TELEPHOTO
}

private data class LensButton(
    val camera: CameraInfo,
    val kind: LensKind,
    val zoomRatio: Float
)

private fun LensKind.lensType(): LensType = when (this) {
    LensKind.ULTRA_WIDE -> LensType.BACK_ULTRA_WIDE
    LensKind.STANDARD -> LensType.BACK_MAIN
    LensKind.TELEPHOTO -> LensType.BACK_TELEPHOTO
}

private fun LensButton.isSelected(currentCamera: CameraInfo?): Boolean {
    if (currentCamera == null) return false
    return when (kind) {
        LensKind.ULTRA_WIDE -> currentCamera.lensType == LensType.BACK_ULTRA_WIDE
        LensKind.STANDARD ->
            currentCamera.lensType == LensType.BACK_MAIN ||
                currentCamera.lensType == LensType.FRONT
        LensKind.TELEPHOTO -> currentCamera.lensType == LensType.BACK_TELEPHOTO
    }
}

/**
 * 以设备识别出的后置摄像头为准，按 广角 -> 标准 -> 长焦 的顺序各取一个镜头。
 * 数量不足时只显示实际存在的镜头图标；前置摄像头只显示一个标准镜头图标。
 */
private fun buildLensButtons(
    availableCameras: List<CameraInfo>,
    currentCamera: CameraInfo?
): List<LensButton> {
    if (currentCamera?.lensType == LensType.FRONT) {
        val frontCamera = availableCameras.firstOrNull { it.lensType == LensType.FRONT }
        return listOfNotNull(
            frontCamera?.let {
                LensButton(
                    camera = it,
                    kind = LensKind.STANDARD,
                    zoomRatio = it.displayIntrinsicZoomRatio.takeIf { ratio -> ratio > 0f } ?: 1f
                )
            }
        )
    }

    return listOf(LensKind.ULTRA_WIDE, LensKind.STANDARD, LensKind.TELEPHOTO)
        .mapNotNull { kind ->
            val candidates = availableCameras.filter {
                it.lensType == kind.lensType() &&
                    it.displayIntrinsicZoomRatio > 0f
            }
            if (candidates.isEmpty()) {
                null
            } else {
                val chosen = candidates.firstOrNull { it.cameraId == currentCamera?.cameraId }
                    ?: candidates.firstOrNull { !it.isVirtualIszLens }
                    ?: candidates.minByOrNull { it.displayIntrinsicZoomRatio }
                chosen?.let {
                    LensButton(
                        camera = it,
                        kind = kind,
                        zoomRatio = it.displayIntrinsicZoomRatio
                    )
                }
            }
        }
}

@Composable
fun ZoomControlBar(
    viewModel: CameraViewModel,
    zoomRatio: Float,
    availableCameras: List<CameraInfo>,
    currentCameraId: String,
    onZoomChange: (Float) -> Unit,
    onZoomStopClick: (Float) -> Unit,
    onLensSwitch: (String) -> Unit,
    onMeteringModeChange: (MeteringMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentCamera = availableCameras.find { it.cameraId == currentCameraId }
    val isCameraReady = currentCamera != null

    // 获取当前相机信息
    val mainCamera = availableCameras.find {
        it.lensType == if (currentCamera?.lensType == LensType.FRONT) {
            LensType.FRONT
        } else {
            LensType.BACK_MAIN
        }
    }

    // 根据可用相机计算变焦档位
    val customFocalLengths by preferenceValue { it.customFocalLengths }
    val hiddenFocalLengths by preferenceValue { it.hiddenFocalLengths }
    val lensZoomStops = remember(availableCameras, currentCamera) {
        viewModel.calculateLensZoomStops(availableCameras, currentCamera)
    }
    val zoomStops = remember(lensZoomStops, mainCamera, currentCamera, customFocalLengths, hiddenFocalLengths) {
        viewModel.allZoomStops(
            lensZoomStops,
            mainCamera,
            currentCamera,
            customFocalLengths,
            hiddenFocalLengths
        )
    }

    val cameraState by viewModel.state.collectAsState()
    val minZoom = remember(cameraState.availableCameras) {
        cameraState.availableCameras
            .filter { it.lensType != LensType.FRONT }
            .minOfOrNull { it.minZoom * it.displayIntrinsicZoomRatio } ?: 1f
    }
    val maxZoom = remember(cameraState.availableCameras) {
        cameraState.availableCameras
            .filter { it.lensType != LensType.FRONT }
            .maxOfOrNull { it.maxZoom * it.displayIntrinsicZoomRatio } ?: 20f
    }

    val lensButtons = remember(availableCameras, currentCamera) {
        buildLensButtons(availableCameras, currentCamera)
    }

    var isContinuousZooming by remember { mutableStateOf(false) }
    var lastInteractionTime by remember { mutableLongStateOf(0L) }
    // 使用内部状态暂存变焦值，避免 StateFlow 异步导致的“拉回”现象
    var internalZoomRatio by remember { mutableFloatStateOf(zoomRatio) }
    var isDragging by remember { mutableStateOf(false) }

    fun closeContinuousZoomBar() {
        if (!isContinuousZooming) {
            return
        }

        val settlement = settleContinuousZoomStop(
            zoomStops = zoomStops,
            zoomRatio = internalZoomRatio
        )
        isContinuousZooming = false
        settlement.snapZoomStop?.let {
            internalZoomRatio = it
            onZoomChange(it)
        }
    }

    // 当不处于拖拽状态且没有临时档位时，或者处于外部变焦（Pinch）过程中，同步外部变焦值
    LaunchedEffect(zoomRatio, isDragging, isContinuousZooming, viewModel.isZooming) {
        if (viewModel.isZooming || (!isDragging && !isContinuousZooming)) {
            internalZoomRatio = zoomRatio
        }
    }

    // 监听外部变焦状态 (如预览 Pinch)
    LaunchedEffect(viewModel.isZooming) {
        if (viewModel.isZooming) {
            isContinuousZooming = true
        }
        lastInteractionTime = System.currentTimeMillis()
    }

    // 滑动结束后保留变焦环一段时间，再回到镜头图标
    LaunchedEffect(isContinuousZooming, lastInteractionTime, isDragging, viewModel.isZooming) {
        if (isContinuousZooming && !isDragging && !viewModel.isZooming) {
            delay(ZoomBarHoldMs)
            if (isContinuousZooming && !isDragging && !viewModel.isZooming) {
                closeContinuousZoomBar()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ZoomBarHeight)
            .pointerInput(isCameraReady, minZoom, maxZoom) {
                if (!isCameraReady) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = {
                        isDragging = true
                        isContinuousZooming = true
                        lastInteractionTime = System.currentTimeMillis()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        lastInteractionTime = System.currentTimeMillis()
                        // 使用指数变焦公式计算新倍率；灵敏度越高，滑动行程越短
                        val newZoom = (
                            internalZoomRatio *
                                exp(-dragAmount.toDouble() * ZoomDragSensitivity)
                            ).toFloat().coerceIn(minZoom, maxZoom)
                        internalZoomRatio = newZoom
                        onZoomChange(newZoom)
                    },
                    onDragEnd = {
                        isDragging = false
                        lastInteractionTime = System.currentTimeMillis()
                    },
                    onDragCancel = {
                        isDragging = false
                        lastInteractionTime = System.currentTimeMillis()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // 变焦环/镜头图标区域
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ZoomBarTrackHeight)
                .align(Alignment.TopCenter),
            contentAlignment = Alignment.Center
        ) {
            if (!isCameraReady) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = AccentColor,
                    strokeWidth = 2.dp
                )
            } else {
                AnimatedContent(
                    targetState = isContinuousZooming,
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        val enter = fadeIn(tween(120))
                        val exit = fadeOut(tween(90))
                        (enter togetherWith exit).using(null)
                    },
                    label = "zoomBarContent"
                ) { continuous ->
                    if (continuous) {
                        ZoomContinuousRuler(
                            zoomRatio = internalZoomRatio,
                            minZoom = minZoom,
                            maxZoom = maxZoom,
                            mainCamera = mainCamera,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        LensSelector(
                            lensButtons = lensButtons,
                            currentCamera = currentCamera,
                            currentCameraId = currentCameraId,
                            onLensSwitch = onLensSwitch,
                            onZoomStopClick = onZoomStopClick,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // 当前焦距：固定在变焦环下方
        if (isCameraReady) {
            Text(
                text = formatFocalLengthMm(internalZoomRatio, mainCamera),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .height(ZoomBarReadoutHeight),
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentColor,
                    textAlign = TextAlign.Center,
                    shadow = ViewfinderTextShadow
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
        }

        // 测光模式按钮：滑动变焦时让出空间
        AnimatedVisibility(
            visible = !isContinuousZooming,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(90)),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            MeteringModeButton(
                mode = cameraState.meteringMode,
                onModeChange = onMeteringModeChange,
                enabled = !cameraState.videoRecordingState.isRecording &&
                    !cameraState.videoRecordingState.isProcessing
            )
        }
    }
}

@Composable
private fun LensSelector(
    lensButtons: List<LensButton>,
    currentCamera: CameraInfo?,
    currentCameraId: String,
    onLensSwitch: (String) -> Unit,
    onZoomStopClick: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        lensButtons.forEach { button ->
            val selected = button.isSelected(currentCamera)
            LensGlyphButton(
                button = button,
                selected = selected,
                onClick = {
                    if (button.camera.cameraId == currentCameraId) {
                        onZoomStopClick(button.zoomRatio)
                    } else {
                        onLensSwitch(button.camera.cameraId)
                    }
                }
            )
        }
    }
}

@Composable
private fun LensGlyphButton(
    button: LensButton,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tint = if (selected) AccentColor else Color.White
    Box(
        modifier = Modifier
            .size(30.dp)
            .pointerInput(button.camera.cameraId, selected) {
                detectTapGestures { onClick() }
            }
            .semantics {
                contentDescription = button.camera.getLensDisplayName()
            },
        contentAlignment = Alignment.Center
    ) {
        LensGlyph(
            kind = button.kind,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 1.dp)
                    .size(width = 10.dp, height = 2.dp)
                    .background(tint, CircleShape)
            )
        }
    }
}

@Composable
private fun LensGlyph(
    kind: LensKind,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        // 先画一层深色描边作为阴影，保证在明亮预览上也能看清线条
        drawLensGlyph(
            kind = kind,
            color = Color.Black.copy(alpha = 0.45f),
            strokeWidth = 2.5f * unit,
            unit = unit
        )
        drawLensGlyph(
            kind = kind,
            color = tint,
            strokeWidth = 1.5f * unit,
            unit = unit
        )
    }
}

private fun DrawScope.drawLensGlyph(
    kind: LensKind,
    color: Color,
    strokeWidth: Float,
    unit: Float
) {
    val stroke = Stroke(
        width = strokeWidth,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round
    )

    fun rect(left: Float, top: Float, width: Float, height: Float, radius: Float) {
        drawRoundRect(
            color = color,
            topLeft = Offset(left * unit, top * unit),
            size = Size(width * unit, height * unit),
            cornerRadius = CornerRadius(radius * unit, radius * unit),
            style = stroke
        )
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
        drawLine(
            color = color,
            start = Offset(x1 * unit, y1 * unit),
            end = Offset(x2 * unit, y2 * unit),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
    }

    fun circle(cx: Float, cy: Float, radius: Float) {
        drawCircle(
            color = color,
            radius = radius * unit,
            center = Offset(cx * unit, cy * unit),
            style = stroke
        )
    }

    fun arc(cx: Float, cy: Float, radius: Float, startAngle: Float, sweepAngle: Float) {
        drawArc(
            color = color,
            startAngle = startAngle,
            sweepAngle = sweepAngle,
            useCenter = false,
            topLeft = Offset((cx - radius) * unit, (cy - radius) * unit),
            size = Size(radius * 2f * unit, radius * 2f * unit),
            style = stroke
        )
    }

    when (kind) {
        LensKind.ULTRA_WIDE -> {
            // 短而宽的镜筒 + 大前组，视场角最宽
            rect(left = 2.0f, top = 6.2f, width = 10.6f, height = 11.6f, radius = 2.6f)
            rect(left = 12.2f, top = 7.4f, width = 3.2f, height = 9.2f, radius = 1.6f)
            circle(cx = 7.4f, cy = 12f, radius = 1.9f)
            line(x1 = 10.2f, y1 = 9.2f, x2 = 10.2f, y2 = 14.8f)
            line(x1 = 15.4f, y1 = 12f, x2 = 21.8f, y2 = 4.0f)
            line(x1 = 15.4f, y1 = 12f, x2 = 21.8f, y2 = 20.0f)
            arc(cx = 15.4f, cy = 12f, radius = 6.4f, startAngle = -52f, sweepAngle = 104f)
        }
        LensKind.STANDARD -> {
            // 中等长度镜筒，标准视场
            rect(left = 4.2f, top = 7.4f, width = 9.2f, height = 9.2f, radius = 2.2f)
            rect(left = 13.0f, top = 8.2f, width = 3.0f, height = 7.6f, radius = 1.5f)
            circle(cx = 8.6f, cy = 12f, radius = 1.9f)
            line(x1 = 10.8f, y1 = 9.4f, x2 = 10.8f, y2 = 14.6f)
            line(x1 = 16.0f, y1 = 12f, x2 = 21.8f, y2 = 7.4f)
            line(x1 = 16.0f, y1 = 12f, x2 = 21.8f, y2 = 16.6f)
            arc(cx = 16.0f, cy = 12f, radius = 5.8f, startAngle = -37f, sweepAngle = 74f)
        }
        LensKind.TELEPHOTO -> {
            // 长而窄的镜筒 + 多组镜片，视场角最窄
            rect(left = 1.6f, top = 9.2f, width = 12.8f, height = 5.6f, radius = 1.6f)
            rect(left = 14.2f, top = 9.8f, width = 3.0f, height = 4.4f, radius = 1.4f)
            line(x1 = 6.4f, y1 = 9.2f, x2 = 6.4f, y2 = 14.8f)
            line(x1 = 10.2f, y1 = 9.2f, x2 = 10.2f, y2 = 14.8f)
            line(x1 = 17.2f, y1 = 12f, x2 = 21.8f, y2 = 9.8f)
            line(x1 = 17.2f, y1 = 12f, x2 = 21.8f, y2 = 14.2f)
            arc(cx = 17.2f, cy = 12f, radius = 4.6f, startAngle = -22f, sweepAngle = 44f)
        }
    }
}

@Composable
private fun ZoomContinuousRuler(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    mainCamera: CameraInfo?,
    modifier: Modifier = Modifier
) {
    val accentColor = AccentColor
    val textMeasurer = rememberTextMeasurer()
    val safeZoom = zoomRatio.coerceAtLeast(0.01f)

    Canvas(
        modifier = modifier.padding(horizontal = 8.dp)
    ) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        // 标尺基线放在轨道底部，当前焦距读数在其下方
        val baseline = height - 5.dp.toPx()
        val majorTickHeight = 9.dp.toPx()
        val minorTickHeight = 4.5.dp.toPx()
        val visibleRatioRange = 1.5f
        val logRangePerPixel = ln(visibleRatioRange.toDouble()) / width

        fun zoomToX(z: Float): Float {
            val safeZ = z.coerceAtLeast(0.0001f)
            return (
                width / 2f +
                    ln(safeZ.toDouble() / safeZoom.toDouble()) / logRangePerPixel
                ).toFloat()
        }

        fun xToZoom(x: Float): Float {
            return (
                safeZoom.toDouble() *
                    exp((x - width / 2f) * logRangePerPixel)
                ).toFloat()
        }

        val minVisibleZoom = xToZoom(0f)
        val maxVisibleZoom = xToZoom(width)

        // 基线
        drawLine(
            color = Color.White.copy(alpha = 0.20f),
            start = Offset(0f, baseline),
            end = Offset(width, baseline),
            strokeWidth = 1.dp.toPx(),
            cap = StrokeCap.Round
        )

        // 主刻度：使用常见 35mm 等效焦距，读数与刻度标签保持一致
        val baseFocalLength = mainCamera?.focalLength35mmEquivalent
            ?.takeIf { it > 0f }
            ?: 23f
        val standardFocalStops = listOf(
            10f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 35f,
            40f, 50f, 70f, 85f, 100f, 135f, 200f,
            250f, 300f, 400f, 500f, 600f
        )
        val majorTicks = standardFocalStops.map { focal ->
            focal to (focal / baseFocalLength)
        }
        val labelStyle = TextStyle(
            fontSize = 8.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            textAlign = TextAlign.Center,
            shadow = ViewfinderTextShadow
        )
        var lastLabelRight = -2.dp.toPx()

        majorTicks.forEach { (focal, step) ->
            if (
                step < minVisibleZoom ||
                step > maxVisibleZoom ||
                step < minZoom ||
                step > maxZoom
            ) {
                return@forEach
            }

            val x = zoomToX(step)
            if (x < 0f || x > width) return@forEach

            drawLine(
                color = Color.White.copy(alpha = 0.85f),
                start = Offset(x, baseline),
                end = Offset(x, baseline - majorTickHeight),
                strokeWidth = 1.3.dp.toPx(),
                cap = StrokeCap.Round
            )

            val label = "${focal.roundToInt()}mm"
            val layout = textMeasurer.measure(
                text = label,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
            val labelLeft = x - layout.size.width.toFloat() / 2f
            val labelRight = labelLeft + layout.size.width.toFloat()
            if (
                labelLeft >= 0f &&
                labelRight <= width &&
                labelLeft > lastLabelRight + 2.dp.toPx()
            ) {
                drawText(
                    textLayoutResult = layout,
                    topLeft = Offset(
                        x = labelLeft,
                        y = (baseline - majorTickHeight - layout.size.height.toFloat() - 1.dp.toPx())
                            .coerceAtLeast(0f)
                    )
                )
                lastLabelRight = labelRight
            }
        }

        // 细刻度：按可视焦距范围选择整齐的毫米间隔，和主刻度共享同一套毫米坐标
        val visibleFocalMin = baseFocalLength * minVisibleZoom
        val visibleFocalMax = baseFocalLength * maxVisibleZoom
        val minorFocalStep = niceFocalStep((visibleFocalMax - visibleFocalMin) / 20f)
        var focal = kotlin.math.floor(visibleFocalMin / minorFocalStep) * minorFocalStep
        while (focal <= visibleFocalMax) {
            val step = focal / baseFocalLength
            if (
                focal > 0f &&
                step >= minZoom &&
                step <= maxZoom &&
                step >= minVisibleZoom &&
                step <= maxVisibleZoom
            ) {
                val x = zoomToX(step)
                if (x in 0f..width) {
                    val isMajor = standardFocalStops.any {
                        abs(it - focal) < minorFocalStep * 0.5f
                    }
                    if (!isMajor) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.40f),
                            start = Offset(x, baseline),
                            end = Offset(x, baseline - minorTickHeight),
                            strokeWidth = 1.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
            focal += minorFocalStep
        }

        // 中心指示器
        val centerX = width / 2f
        drawCircle(
            color = accentColor.copy(alpha = 0.22f),
            radius = 6.dp.toPx(),
            center = Offset(centerX, baseline)
        )
        drawLine(
            color = accentColor,
            start = Offset(centerX, baseline - majorTickHeight),
            end = Offset(centerX, baseline + 1.dp.toPx()),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

private fun niceFocalStep(rawStep: Float): Float {
    val steps = floatArrayOf(
        0.5f, 1f, 2f, 5f, 10f, 20f, 25f, 50f, 100f, 200f, 500f, 1000f
    )
    return steps.firstOrNull { it >= rawStep } ?: steps.last()
}

/**
 * 变焦倍率转换为 35mm 等效焦距（mm）
 */
private fun formatFocalLengthMm(zoomRatio: Float, mainCamera: CameraInfo?): String {
    val baseFocalLength = mainCamera?.focalLength35mmEquivalent
        ?.takeIf { it > 0f }
        ?: 23f
    val focalLength = (baseFocalLength * zoomRatio.coerceAtLeast(0.01f)).roundToInt()
    return "${focalLength}mm"
}