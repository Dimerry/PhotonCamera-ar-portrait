package com.hinnka.mycamera.ui.camera

import com.hinnka.mycamera.ui.prefs.preferenceValue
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * 显示模式：变焦倍率 or 35mm等效焦距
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
private val LensSelectorWidth = 80.dp
private const val ZoomDragSensitivity = 0.0045f
/** 变焦环常驻显示；拉大可视倍率范围，让刻度间距大幅缩短 */
private const val ZoomRingVisibleRatioRange = 6f

private enum class LensKind {
    ULTRA_WIDE,
    STANDARD,
    TELEPHOTO
}

/** 一个焦距范围段。start/end 为变焦倍率，cameraId 为该段对应的物理镜头。 */
private data class ZoomSegment(
    val kind: LensKind,
    val start: Float,
    val end: Float,
    val cameraId: String?,
    val cameraLabel: String?
)

private fun pickZoomCamera(candidates: List<CameraInfo>, prefer: (CameraInfo) -> Float): CameraInfo? {
    return candidates.firstOrNull { !it.isVirtualIszLens }
        ?: candidates.minByOrNull(prefer)
}

/**
 * 将当前相机的变焦范围拆成 广角 / 标准 / 长焦 三个焦距范围段。
 * 有对应物理镜头时优先挂到该镜头；没有时保留范围段，点击直接变焦到段起点。
 */
private fun buildZoomSegments(
    availableCameras: List<CameraInfo>,
    currentCamera: CameraInfo?,
    minZoom: Float,
    maxZoom: Float
): List<ZoomSegment> {
    if (currentCamera?.lensType == LensType.FRONT) {
        return listOf(
            ZoomSegment(
                kind = LensKind.STANDARD,
                start = minZoom,
                end = maxZoom,
                cameraId = currentCamera.cameraId,
                cameraLabel = currentCamera.getLensDisplayName()
            )
        )
    }

    val zoomCameras = availableCameras.filter {
        it.lensType != LensType.FRONT &&
            it.lensType != LensType.BACK_MACRO &&
            it.displayIntrinsicZoomRatio > 0f
    }

    val wideCamera = pickZoomCamera(
        zoomCameras.filter { it.lensType == LensType.BACK_ULTRA_WIDE }
    ) { it.displayIntrinsicZoomRatio }
    val mainCamera = pickZoomCamera(
        zoomCameras.filter { it.lensType == LensType.BACK_MAIN }
    ) { abs(it.displayIntrinsicZoomRatio - 1f) }
    val teleCameras = zoomCameras
        .filter { it.lensType == LensType.BACK_TELEPHOTO }
        .sortedBy { it.displayIntrinsicZoomRatio }
    val teleCamera = teleCameras.firstOrNull()

    val mainRatio = (mainCamera?.displayIntrinsicZoomRatio ?: 1f).coerceIn(minZoom, maxZoom)
    val teleStart = teleCamera?.displayIntrinsicZoomRatio?.coerceIn(minZoom, maxZoom)
    val segments = mutableListOf<ZoomSegment>()

    if (wideCamera != null || minZoom < mainRatio - 0.01f) {
        segments += ZoomSegment(
            kind = LensKind.ULTRA_WIDE,
            start = minZoom,
            end = mainRatio,
            cameraId = wideCamera?.cameraId,
            cameraLabel = wideCamera?.getLensDisplayName()
        )
    }

    segments += ZoomSegment(
        kind = LensKind.STANDARD,
        start = mainRatio,
        end = if (teleStart != null && teleStart > mainRatio + 0.01f) teleStart else maxZoom,
        cameraId = mainCamera?.cameraId,
        cameraLabel = mainCamera?.getLensDisplayName()
    )

    if (teleCamera != null && teleStart != null) {
        segments += ZoomSegment(
            kind = LensKind.TELEPHOTO,
            start = teleStart,
            end = maxZoom,
            cameraId = teleCamera.cameraId,
            cameraLabel = teleCamera.getLensDisplayName()
        )
    }

    return segments.sortedBy { it.start }
}

private fun findSelectedSegment(
    segments: List<ZoomSegment>,
    zoomRatio: Float
): ZoomSegment? {
    if (segments.isEmpty()) return null
    return segments.lastOrNull { zoomRatio >= it.start - 0.01f } ?: segments.first()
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

    val zoomCameras = remember(availableCameras, currentCamera) {
        if (currentCamera?.lensType == LensType.FRONT) {
            availableCameras.filter { it.lensType == LensType.FRONT && it.displayIntrinsicZoomRatio > 0f }
        } else {
            availableCameras.filter {
                it.lensType != LensType.FRONT &&
                    it.lensType != LensType.BACK_MACRO &&
                    it.displayIntrinsicZoomRatio > 0f
            }
        }
    }
    val minZoom = remember(zoomCameras) {
        zoomCameras.minOfOrNull { it.minZoom * it.displayIntrinsicZoomRatio } ?: 1f
    }
    val maxZoom = remember(zoomCameras) {
        zoomCameras.maxOfOrNull { it.maxZoom * it.displayIntrinsicZoomRatio } ?: 20f
    }

    val segments = remember(availableCameras, currentCamera, minZoom, maxZoom) {
        buildZoomSegments(availableCameras, currentCamera, minZoom, maxZoom)
    }

    val cameraState by viewModel.state.collectAsState()

    var internalZoomRatio by remember { mutableFloatStateOf(zoomRatio) }
    var isDragging by remember { mutableStateOf(false) }

    val selectedSegment = findSelectedSegment(segments, internalZoomRatio)

    fun settleZoom() {
        val settlement = settleContinuousZoomStop(
            zoomStops = zoomStops,
            zoomRatio = internalZoomRatio
        )
        settlement.snapZoomStop?.let {
            internalZoomRatio = it
            onZoomChange(it)
        }
    }

    // 外部变焦（Pinch/音量键）同步；拖拽期间以内部值为准，避免“拉回”
    LaunchedEffect(zoomRatio, isDragging) {
        if (!isDragging) {
            internalZoomRatio = zoomRatio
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
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val newZoom = (
                            internalZoomRatio *
                                exp(-dragAmount.toDouble() * ZoomDragSensitivity)
                            ).toFloat().coerceIn(minZoom, maxZoom)
                        internalZoomRatio = newZoom
                        onZoomChange(newZoom)
                    },
                    onDragEnd = {
                        isDragging = false
                        settleZoom()
                    },
                    onDragCancel = {
                        isDragging = false
                        settleZoom()
                    }
                )
            }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ZoomBarTrackHeight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LensSelector(
                    segments = segments,
                    selectedSegment = selectedSegment,
                    onSegmentClick = { segment ->
                        if (segment.cameraId != null && segment.cameraId != currentCameraId) {
                            onLensSwitch(segment.cameraId)
                        } else {
                            onZoomStopClick(segment.start.coerceIn(minZoom, maxZoom))
                        }
                    },
                    modifier = Modifier
                        .width(LensSelectorWidth)
                        .fillMaxHeight()
                )

                Spacer(modifier = Modifier.width(4.dp))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    if (!isCameraReady) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = AccentColor,
                            strokeWidth = 2.dp
                        )
                    } else {
                        ZoomContinuousRuler(
                            zoomRatio = internalZoomRatio,
                            minZoom = minZoom,
                            maxZoom = maxZoom,
                            mainCamera = mainCamera,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                MeteringModeButton(
                    mode = cameraState.meteringMode,
                    onModeChange = onMeteringModeChange,
                    enabled = !cameraState.videoRecordingState.isRecording &&
                        !cameraState.videoRecordingState.isProcessing
                )
            }

            // 当前焦距：固定在变焦环下方
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ZoomBarReadoutHeight)
                    .padding(start = LensSelectorWidth + 4.dp, end = 36.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isCameraReady) {
                    Text(
                        text = formatFocalLengthMm(internalZoomRatio, mainCamera),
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
            }
        }
    }
}

@Composable
private fun LensSelector(
    segments: List<ZoomSegment>,
    selectedSegment: ZoomSegment?,
    onSegmentClick: (ZoomSegment) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        segments.forEach { segment ->
            LensGlyphButton(
                segment = segment,
                selected = segment == selectedSegment,
                onClick = { onSegmentClick(segment) }
            )
        }
    }
}

@Composable
private fun LensGlyphButton(
    segment: ZoomSegment,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tint = if (selected) AccentColor else Color.White
    Box(
        modifier = Modifier
            .size(26.dp)
            .pointerInput(segment.kind, segment.start, segment.end, segment.cameraId) {
                detectTapGestures { onClick() }
            }
            .semantics {
                contentDescription = segment.cameraLabel ?: segment.kind.name
            },
        contentAlignment = Alignment.Center
    ) {
        LensGlyph(
            kind = segment.kind,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(width = 8.dp, height = 2.dp)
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

    Canvas(modifier = modifier.padding(horizontal = 2.dp)) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        // 常驻变焦环：保留原设计的刻度样式，只把可视倍率范围拉大，缩短刻度间距
        val logRangePerPixel = ln(ZoomRingVisibleRatioRange.toDouble()) / width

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

        // 主刻度：原设计为底部竖线 + 顶部数字
        val majorSteps = listOf(
            0.5f, 0.75f, 1f, 1.5f, 2f, 2.5f, 3f, 4f, 5f,
            6f, 8f, 10f, 12f, 15f, 20f, 30f, 50f
        )
        val labelStyle = TextStyle(
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            textAlign = TextAlign.Center,
            shadow = ViewfinderTextShadow
        )
        var lastLabelRight = -2.dp.toPx()

        majorSteps.forEach { step ->
            if (
                step < minVisibleZoom ||
                step > maxVisibleZoom
            ) {
                return@forEach
            }

            val x = zoomToX(step)
            if (x < 0f || x > width) return@forEach

            val tickHeight = 12.dp.toPx()
            val tickWidth = 1.5.dp.toPx()
            drawRect(
                color = Color.White.copy(alpha = 0.8f),
                topLeft = Offset(x - tickWidth / 2f, height - tickHeight),
                size = Size(tickWidth, tickHeight)
            )

            val label = zoomRatioToFocalLength(step, mainCamera)
            val textLayout = textMeasurer.measure(
                text = label,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
            val labelLeft = x - textLayout.size.width.toFloat() / 2f
            val labelRight = labelLeft + textLayout.size.width.toFloat()
            if (
                labelLeft >= 0f &&
                labelRight <= width &&
                labelLeft > lastLabelRight + 2.dp.toPx()
            ) {
                drawText(
                    textLayoutResult = textLayout,
                    topLeft = Offset(x - textLayout.size.width / 2f, 0f)
                )
                lastLabelRight = labelRight
            }
        }

        // 细刻度：倍率越高越稀，避免在缩短后的间距里挤成一片
        val minorStep = when {
            safeZoom >= 10f -> 0.5f
            safeZoom >= 4f -> 0.25f
            else -> 0.1f
        }
        var minor = (kotlin.math.floor(minVisibleZoom / minorStep) * minorStep)
        while (minor <= maxVisibleZoom) {
            if (minor >= minZoom && minor <= maxZoom && minor >= 0.01f) {
                val x = zoomToX(minor)
                if (x in 0f..width) {
                    val isMajor = majorSteps.any { abs(it - minor) < minorStep * 0.5f }
                    if (!isMajor) {
                        val tickHeight = 6.dp.toPx()
                        val tickWidth = 1.dp.toPx()
                        drawRect(
                            color = Color.White.copy(alpha = 0.4f),
                            topLeft = Offset(x - tickWidth / 2f, height - tickHeight),
                            size = Size(tickWidth, tickHeight)
                        )
                    }
                }
            }
            minor += minorStep
        }

        // 中心指示器：原设计
        val centerX = width / 2f
        drawCircle(
            color = accentColor.copy(alpha = 0.2f),
            center = Offset(centerX, height - 6.dp.toPx()),
            radius = 8.dp.toPx()
        )
        drawRect(
            color = accentColor,
            topLeft = Offset(centerX - 1.dp.toPx(), height - 15.dp.toPx()),
            size = Size(2.dp.toPx(), 15.dp.toPx())
        )
    }
}

/**
 * 变焦倍率转换为 35mm 等效焦距（不带单位）
 */
private fun zoomRatioToFocalLength(zoomRatio: Float, mainCamera: CameraInfo?): String {
    val baseFocalLength = mainCamera?.focalLength35mmEquivalent
        ?.takeIf { it > 0f }
        ?: 23f
    return (baseFocalLength * zoomRatio).roundToInt().toString()
}

/**
 * 变焦倍率转换为 35mm 等效焦距（mm）
 */
private fun formatFocalLengthMm(zoomRatio: Float, mainCamera: CameraInfo?): String {
    return zoomRatioToFocalLength(zoomRatio, mainCamera) + "mm"
}
