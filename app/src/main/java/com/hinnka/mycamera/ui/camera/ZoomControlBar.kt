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

private val ZoomBarHeight = 50.dp
private val ZoomBarTrackHeight = 32.dp
private val ZoomBarReadoutHeight = 18.dp
private val LensSelectorWidth = 120.dp
private const val ZoomDragSensitivity = 0.0045f
private const val ZoomRingVisibleRatioRange = 2.6f

private enum class LensKind {
    ULTRA_WIDE,
    STANDARD,
    TELEPHOTO
}

private data class LensChoice(
    val camera: CameraInfo,
    val kind: LensKind
)

private fun LensKind.matches(camera: CameraInfo?): Boolean {
    if (camera == null) return false
    return when (this) {
        LensKind.ULTRA_WIDE -> camera.lensType == LensType.BACK_ULTRA_WIDE
        LensKind.STANDARD ->
            camera.lensType == LensType.BACK_MAIN || camera.lensType == LensType.FRONT
        LensKind.TELEPHOTO -> camera.lensType == LensType.BACK_TELEPHOTO
    }
}

private fun LensKind.lensType(): LensType = when (this) {
    LensKind.ULTRA_WIDE -> LensType.BACK_ULTRA_WIDE
    LensKind.STANDARD -> LensType.BACK_MAIN
    LensKind.TELEPHOTO -> LensType.BACK_TELEPHOTO
}

private fun pickCamera(candidates: List<CameraInfo>, prefer: (CameraInfo) -> Float): CameraInfo? {
    return candidates.firstOrNull { !it.isVirtualIszLens }
        ?: candidates.minByOrNull(prefer)
}

/**
 * 以设备识别出的后置摄像头为准，按 广角 -> 标准 -> 长焦 排列。
 * 前置摄像头只显示一个标准镜头；数量不足时只显示实际存在的镜头。
 */
private fun buildLensChoices(
    availableCameras: List<CameraInfo>,
    currentCamera: CameraInfo?
): List<LensChoice> {
    if (currentCamera?.lensType == LensType.FRONT) {
        val front = availableCameras.firstOrNull { it.lensType == LensType.FRONT }
        return listOfNotNull(front?.let { LensChoice(it, LensKind.STANDARD) })
    }

    return listOf(LensKind.ULTRA_WIDE, LensKind.STANDARD, LensKind.TELEPHOTO)
        .mapNotNull { kind ->
            val candidates = availableCameras.filter {
                it.lensType == kind.lensType() && it.displayIntrinsicZoomRatio > 0f
            }
            val chosen = pickCamera(candidates) {
                if (kind == LensKind.STANDARD) abs(it.displayIntrinsicZoomRatio - 1f)
                else it.displayIntrinsicZoomRatio
            }
            chosen?.let { LensChoice(it, kind) }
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

    val mainCamera = availableCameras.find {
        it.lensType == if (currentCamera?.lensType == LensType.FRONT) {
            LensType.FRONT
        } else {
            LensType.BACK_MAIN
        }
    }

    val lensChoices = remember(availableCameras, currentCamera) {
        buildLensChoices(availableCameras, currentCamera)
    }

    // 当前镜头的变焦范围：选择镜头后只在这个范围内缩放，不再自动切换镜头。
    // 焦段起点=本镜头最小焦距，终点=下一颗镜头起点（最后一颗用自身最大焦距）。
    val cameraIntrinsic = currentCamera?.displayIntrinsicZoomRatio
        ?.takeIf { it > 0f }
        ?: currentCamera?.intrinsicZoomRatio?.takeIf { it > 0f }
        ?: 1f
    val minZoom = remember(currentCamera) {
        // 每颗镜头的起点固定在自己的 1x（16/24/69mm），不再把硬件允许的
        // 0.x 额外数码缩小算进来，否则中心指示器会跑到标称焦距的左侧。
        currentCamera?.let { maxOf(it.minZoom, 1f) * cameraIntrinsic } ?: 1f
    }
    val physicalMaxZoom = remember(currentCamera) {
        currentCamera?.let { it.maxZoom * cameraIntrinsic } ?: 1f
    }
    val maxZoom = remember(currentCamera, lensChoices, physicalMaxZoom) {
        val currentIndex = lensChoices.indexOfFirst { it.camera.cameraId == currentCamera?.cameraId }
        val nextStart = lensChoices
            .getOrNull(currentIndex + 1)
            ?.camera
            ?.displayIntrinsicZoomRatio
            ?.takeIf { it > 0f }
        when {
            currentCamera == null -> 1f
            nextStart != null -> minOf(physicalMaxZoom, nextStart)
            else -> physicalMaxZoom
        }
    }

    // 当前镜头的 35mm 等效焦距基准
    val mainIntrinsic = mainCamera?.displayIntrinsicZoomRatio
        ?.takeIf { it > 0f }
        ?: 1f
    val mainFocal = mainCamera?.focalLength35mmEquivalent
        ?.takeIf { it > 0f }
        ?: 23f
    val cameraFocalBase = currentCamera?.focalLength35mmEquivalent
        ?.takeIf { it > 0f }
        ?: (mainFocal * cameraIntrinsic / mainIntrinsic)

    // 根据当前相机计算变焦档位，并限制在当前镜头的焦距段内
    val customFocalLengths by preferenceValue { it.customFocalLengths }
    val hiddenFocalLengths by preferenceValue { it.hiddenFocalLengths }
    val lensZoomStops = remember(availableCameras, currentCamera) {
        viewModel.calculateLensZoomStops(availableCameras, currentCamera)
    }
    val zoomStops = remember(
        lensZoomStops, mainCamera, currentCamera, customFocalLengths, hiddenFocalLengths, minZoom, maxZoom
    ) {
        viewModel.allZoomStops(
            lensZoomStops,
            mainCamera,
            currentCamera,
            customFocalLengths,
            hiddenFocalLengths
        ).filter { it >= minZoom - 0.01f && it <= maxZoom + 0.01f }
    }

    val cameraState by viewModel.state.collectAsState()

    var internalZoomRatio by remember { mutableFloatStateOf(zoomRatio) }
    var isDragging by remember { mutableStateOf(false) }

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

    // 外部变焦同步；拖拽期间以内部值为准
    LaunchedEffect(zoomRatio, isDragging, minZoom, maxZoom) {
        if (!isDragging) {
            val clamped = zoomRatio.coerceIn(minZoom, maxZoom)
            internalZoomRatio = clamped
            // 镜头起点/终点变了（例如切镜头后新镜头最小焦距更高）时，
            // 把硬件变焦也拉回范围内，避免读数已经夹住、画面却还停在范围外。
            if (abs(clamped - zoomRatio) > 0.001f) onZoomChange(clamped)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ZoomBarHeight)
            .pointerInput(isCameraReady, minZoom, maxZoom) {
                if (!isCameraReady) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { isDragging = true },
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
                    choices = lensChoices,
                    currentCamera = currentCamera,
                    currentCameraId = currentCameraId,
                    onLensClick = { choice ->
                        if (choice.camera.cameraId == currentCameraId) {
                            onZoomStopClick(
                                choice.camera.displayIntrinsicZoomRatio
                                    .takeIf { it > 0f } ?: 1f
                            )
                        } else {
                            onLensSwitch(choice.camera.cameraId)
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
                            cameraIntrinsic = cameraIntrinsic,
                            cameraFocalBase = cameraFocalBase,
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
                        text = formatFocalLengthMm(internalZoomRatio, cameraIntrinsic, cameraFocalBase),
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
    choices: List<LensChoice>,
    currentCamera: CameraInfo?,
    currentCameraId: String,
    onLensClick: (LensChoice) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        choices.forEach { choice ->
            val selected = choice.kind.matches(currentCamera)
            LensGlyphButton(
                choice = choice,
                selected = selected,
                onClick = { onLensClick(choice) }
            )
        }
    }
}

@Composable
private fun LensGlyphButton(
    choice: LensChoice,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tint = if (selected) AccentColor else Color.White
    Box(
        modifier = Modifier
            .size(30.dp)
            .pointerInput(choice.camera.cameraId, selected) {
                detectTapGestures { onClick() }
            }
            .semantics {
                contentDescription = choice.camera.getLensDisplayName()
            },
        contentAlignment = Alignment.Center
    ) {
        LensGlyph(
            kind = choice.kind,
            tint = tint,
            modifier = Modifier.size(28.dp)
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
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
        // 深色描边阴影，保证在明亮预览上也能看清线条
        drawLensGlyph(
            kind = kind,
            color = Color.Black.copy(alpha = 0.5f),
            strokeWidth = 2.2f * unit,
            unit = unit
        )
        drawLensGlyph(
            kind = kind,
            color = tint,
            strokeWidth = 1.15f * unit,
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

    // 统一方向：镜筒水平，前组镜片一律朝右
    when (kind) {
        LensKind.ULTRA_WIDE -> {
            // 广角：短而宽的镜筒 + 大前组 + 较疏的镜片环
            rect(left = 1.5f, top = 7.5f, width = 16.5f, height = 9.0f, radius = 2.0f)
            rect(left = 18.0f, top = 8.2f, width = 3.5f, height = 7.6f, radius = 1.6f)
            circle(cx = 15.4f, cy = 12f, radius = 2.2f)
            line(x1 = 7.8f, y1 = 8.3f, x2 = 7.8f, y2 = 15.7f)
            line(x1 = 9.6f, y1 = 8.3f, x2 = 9.6f, y2 = 15.7f)
            line(x1 = 18.0f, y1 = 9.2f, x2 = 21.5f, y2 = 9.2f)
            line(x1 = 18.0f, y1 = 14.8f, x2 = 21.5f, y2 = 14.8f)
        }
        LensKind.STANDARD -> {
            // 标准：中等长度镜筒 + 两组镜片环
            rect(left = 3.5f, top = 8.0f, width = 15.5f, height = 8.0f, radius = 1.8f)
            rect(left = 19.0f, top = 8.8f, width = 2.8f, height = 6.4f, radius = 1.4f)
            line(x1 = 7.4f, y1 = 8.4f, x2 = 7.4f, y2 = 15.6f)
            line(x1 = 9.0f, y1 = 8.4f, x2 = 9.0f, y2 = 15.6f)
            line(x1 = 12.8f, y1 = 8.4f, x2 = 12.8f, y2 = 15.6f)
            line(x1 = 14.4f, y1 = 8.4f, x2 = 14.4f, y2 = 15.6f)
            circle(cx = 11.2f, cy = 12f, radius = 1.7f)
            line(x1 = 19.0f, y1 = 9.6f, x2 = 21.8f, y2 = 9.6f)
            line(x1 = 19.0f, y1 = 14.4f, x2 = 21.8f, y2 = 14.4f)
        }
        LensKind.TELEPHOTO -> {
            // 长焦：长而窄的镜筒 + 镜片环 + 三脚架环
            rect(left = 0.8f, top = 9.2f, width = 19.2f, height = 5.6f, radius = 1.4f)
            rect(left = 20.0f, top = 9.8f, width = 2.5f, height = 4.4f, radius = 1.2f)
            line(x1 = 11.0f, y1 = 9.4f, x2 = 11.0f, y2 = 14.6f)
            line(x1 = 12.6f, y1 = 9.4f, x2 = 12.6f, y2 = 14.6f)
            line(x1 = 14.2f, y1 = 9.4f, x2 = 14.2f, y2 = 14.6f)
            line(x1 = 8.0f, y1 = 14.8f, x2 = 8.0f, y2 = 18.2f)
            line(x1 = 16.0f, y1 = 14.8f, x2 = 16.0f, y2 = 18.2f)
            line(x1 = 7.0f, y1 = 18.2f, x2 = 17.0f, y2 = 18.2f)
            circle(cx = 12.0f, cy = 17.0f, radius = 0.8f)
            line(x1 = 20.0f, y1 = 10.4f, x2 = 22.5f, y2 = 10.4f)
            line(x1 = 20.0f, y1 = 13.6f, x2 = 22.5f, y2 = 13.6f)
        }
    }
}

private fun focalAt(
    zoomRatio: Float,
    cameraIntrinsic: Float,
    cameraFocalBase: Float
): Float {
    return cameraFocalBase * (zoomRatio / cameraIntrinsic)
}

private fun zoomForFocal(
    focal: Float,
    cameraIntrinsic: Float,
    cameraFocalBase: Float
): Float {
    return cameraIntrinsic * (focal / cameraFocalBase)
}

private fun niceFocalStep(rawStep: Float): Float {
    val steps = floatArrayOf(
        0.5f, 1f, 2f, 5f, 10f, 20f, 25f, 50f, 100f, 200f, 500f, 1000f
    )
    return steps.firstOrNull { it >= rawStep } ?: steps.last()
}

@Composable
private fun ZoomContinuousRuler(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    cameraIntrinsic: Float,
    cameraFocalBase: Float,
    modifier: Modifier = Modifier
) {
    val accentColor = AccentColor
    val textMeasurer = rememberTextMeasurer()

    Canvas(modifier = modifier.padding(horizontal = 2.dp)) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        val safeMin = minZoom.coerceAtLeast(0.01f)
        val safeMax = maxZoom.coerceAtLeast(safeMin)
        val safeZoom = zoomRatio.coerceIn(safeMin, safeMax)

        // 常驻变焦环：原设计的滚动刻度尺，中心固定、刻度随缩放滚动。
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
                safeZoom.toDouble() * exp((x - width / 2f) * logRangePerPixel)
                ).toFloat()
        }

        val minVisibleZoom = maxOf(xToZoom(0f), safeMin)
        val maxVisibleZoom = minOf(xToZoom(width), safeMax)

        val focalMin = focalAt(safeMin, cameraIntrinsic, cameraFocalBase)
        val focalMax = focalAt(safeMax, cameraIntrinsic, cameraFocalBase)

        val labelStyle = TextStyle(
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            textAlign = TextAlign.Center,
            shadow = ViewfinderTextShadow
        )

        // 主刻度：只显示当前镜头真实存在的焦距段，不凭空补 12mm 之类的段
        val standardFocals = listOf(
            10f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 35f, 40f, 50f, 70f,
            85f, 100f, 135f, 200f, 250f, 300f, 400f, 500f, 600f, 800f
        ).filter { it >= focalMin - 0.5f && it <= focalMax + 0.5f }

        val majorFocals = buildList {
            addAll(standardFocals)
            if (standardFocals.none { abs(it - focalMin) < 0.5f }) add(focalMin)
            if (standardFocals.none { abs(it - focalMax) < 0.5f }) add(focalMax)
            // 常用重点焦段（在范围内时强制标记；24mm 是广角/标准交界常用焦段）
            listOf(24f, 28f, 35f, 50f).forEach { key ->
                if (key >= focalMin - 0.8f && key <= focalMax + 0.8f && none { abs(it - key) < 0.5f }) add(key)
            }
            // 广角端常见边界 24mm：若焦段终点接近 24mm，确保标出
            if (focalMax in 22f..26f && none { abs(it - 24f) < 0.6f }) add(24f)
        }.distinct().sorted()

        var lastLabelRight = -2.dp.toPx()

        majorFocals.forEach { focal ->
            val zRaw = zoomForFocal(focal, cameraIntrinsic, cameraFocalBase)
            val z = when {
                zRaw < safeMin && focal >= focalMin - 1.0f -> safeMin
                zRaw > safeMax && focal <= focalMax + 1.0f -> safeMax
                else -> zRaw
            }
            if (z < safeMin - 0.001f || z > safeMax + 0.001f) return@forEach
            if (z < minVisibleZoom || z > maxVisibleZoom) return@forEach
            val x = zoomToX(z)
            if (x < 0f || x > width) return@forEach

            val tickHeight = 12.dp.toPx()
            val tickWidth = 1.3.dp.toPx()
            drawRect(
                color = Color.White.copy(alpha = 0.85f),
                topLeft = Offset(x - tickWidth / 2f, height - tickHeight),
                size = Size(tickWidth, tickHeight)
            )

            val label = focal.roundToInt().toString()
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
                labelLeft > lastLabelRight + 1.dp.toPx()
            ) {
                drawText(
                    textLayoutResult = textLayout,
                    topLeft = Offset(x - textLayout.size.width / 2f, 0f)
                )
                lastLabelRight = labelRight
            }
        }

        // 细刻度：按当前镜头焦距段自动选择整齐的毫米间隔
        val minorFocalStep = niceFocalStep((focalMax - focalMin) / 28f)
        var focal = kotlin.math.floor(focalMin / minorFocalStep) * minorFocalStep
        while (focal <= focalMax) {
            val z = zoomForFocal(focal, cameraIntrinsic, cameraFocalBase)
            if (z >= safeMin - 0.001f && z <= safeMax + 0.001f &&
                z >= minVisibleZoom && z <= maxVisibleZoom
            ) {
                val x = zoomToX(z)
                if (x in 0f..width) {
                    val isMajor = majorFocals.any { abs(it - focal) < minorFocalStep * 0.5f }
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
            focal += minorFocalStep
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

private fun formatFocalLengthMm(
    zoomRatio: Float,
    cameraIntrinsic: Float,
    cameraFocalBase: Float
): String {
    return "${focalAt(zoomRatio, cameraIntrinsic, cameraFocalBase).roundToInt()}mm"
}
