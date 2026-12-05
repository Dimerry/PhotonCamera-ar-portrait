package com.hinnka.mycamera.ui.gallery

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.dimerry.artrack.Backend
import com.dimerry.artrack.ImageKit
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CloudAlbumTabContent(
    items: List<Backend.RemoteItem>,
    loading: Boolean,
    error: String?,
    selectedIds: Set<String>,
    albumDir: File,
    backend: Backend,
    onRefresh: () -> Unit,
    onItemClick: (Int) -> Unit,
    onItemLongClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.background(Color(0xFF151515))) {
        when {
            loading && items.isEmpty() -> {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = AccentColor
                )
            }

            error != null && items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = error,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    androidx.compose.material3.Button(onClick = onRefresh) {
                        Text(stringResource(R.string.refresh))
                    }
                }
            }

            items.isEmpty() -> {
                Text(
                    text = stringResource(R.string.settings_ar_sync_empty),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp)
                )
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                        val isSelected = selectedIds.contains(item.id)
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.White.copy(alpha = 0.06f))
                                .combinedClickable(
                                    onClick = { onItemClick(index) },
                                    onLongClick = { onItemLongClick(index) }
                                )
                        ) {
                            CloudThumb(
                                item = item,
                                backend = backend,
                                albumDir = albumDir,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (isSelected) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(AccentColor.copy(alpha = 0.28f))
                                )
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CloudPhotoDetailScreen(
    items: List<Backend.RemoteItem>,
    initialIndex: Int,
    backend: Backend,
    albumDir: File,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit = {},
    onPrint: (Backend.RemoteItem) -> Unit = {},
    onPlayVideo: (Backend.RemoteItem) -> Unit = {},
    onChangeVideo: (Backend.RemoteItem) -> Unit = {}
) {
    BackHandler(onBack = onDismiss)
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        pageCount = { items.size }
    )
    val context = LocalContext.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val item = items.getOrNull(page) ?: return@HorizontalPager
            var file by remember(item.id, item.imageName) { mutableStateOf<File?>(null) }
            var loading by remember(item.id, item.imageName) { mutableStateOf(true) }
            LaunchedEffect(item.id, item.imageName) {
                loading = true
                file = withContext(Dispatchers.IO) {
                    ensureCloudImageFile(backend, albumDir, item)
                }
                loading = false
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val local = file
                if (local != null && local.exists()) {
                    AsyncImage(
                        model = local,
                        contentDescription = item.displayName(),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (loading) {
                    CircularProgressIndicator(color = AccentColor)
                } else {
                    Text(
                        text = stringResource(R.string.settings_ar_cloud_load_failed),
                        color = Color.White.copy(alpha = 0.7f)
                    )
                }
            }
        }

        // top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = Color.White
                )
            }
            val item = items.getOrNull(pagerState.currentPage)
            Text(
                text = item?.displayName() ?: "",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
        }

        // bottom actions
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val item = items.getOrNull(pagerState.currentPage)
            val hasVideo = item?.hasVideo() == true

            // 最右边删除（红字）；左侧放功能按钮
            Row(verticalAlignment = Alignment.CenterVertically) {
                CloudDetailAction(
                    label = "打印",
                    labelColor = Color.White,
                    onClick = {
                        val target = item ?: return@CloudDetailAction
                        onPrint(target)
                    }
                )
                if (hasVideo) {
                    CloudDetailAction(
                        label = "播放视频",
                        labelColor = Color.White,
                        onClick = {
                            val target = item ?: return@CloudDetailAction
                            onPlayVideo(target)
                        }
                    )
                    CloudDetailAction(
                        label = "更换视频",
                        labelColor = Color.White,
                        onClick = {
                            val target = item ?: return@CloudDetailAction
                            onChangeVideo(target)
                        }
                    )
                } else {
                    CloudDetailAction(
                        label = "上传视频",
                        labelColor = Color.White,
                        onClick = {
                            val target = item ?: return@CloudDetailAction
                            onChangeVideo(target)
                        }
                    )
                }
            }

            CloudDetailAction(
                label = stringResource(R.string.delete),
                labelColor = Color(0xFFFF6B6B),
                onClick = {
                    val target = item ?: return@CloudDetailAction
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            try { backend.deleteItem(target.id) } catch (t: Throwable) { t.message ?: "error" }
                        }
                        if (err != null) {
                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, R.string.delete, Toast.LENGTH_SHORT).show()
                            onDeleted()
                            onDismiss()
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun CloudDetailAction(
    label: String,
    labelColor: Color = Color.White,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(text = label, color = labelColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun CloudFullPreview(
    item: Backend.RemoteItem,
    backend: Backend,
    albumDir: File,
    modifier: Modifier = Modifier
) {
    var file by remember(item.id, item.imageName) { mutableStateOf<File?>(null) }
    var thumb by remember(item.id, item.imageName) { mutableStateOf<File?>(null) }
    var loading by remember(item.id, item.imageName) { mutableStateOf(true) }
    LaunchedEffect(item.id, item.imageName) {
        loading = true
        thumb = withContext(Dispatchers.IO) {
            val t = File(albumDir, "th_${item.id}.jpg")
            if (t.exists() && t.length() > 0) t else null
        }
        file = withContext(Dispatchers.IO) { ensureCloudImageFile(backend, albumDir, item) }
        if (file == null) {
            // 尝试用缩略图
            val t = withContext(Dispatchers.IO) {
                val tf = File(albumDir, "th_${item.id}.jpg")
                if (tf.exists() && tf.length() > 0) tf else {
                    loadCloudThumb(backend, albumDir, item)
                    val tf2 = File(albumDir, "th_${item.id}.jpg")
                    if (tf2.exists() && tf2.length() > 0) tf2 else null
                }
            }
            thumb = t
        }
        loading = false
    }
    Box(modifier = modifier.background(Color(0xFF111111)), contentAlignment = Alignment.Center) {
        val local = file ?: thumb
        if (local != null && local.exists()) {
            AsyncImage(
                model = local,
                contentDescription = item.displayName(),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else if (loading) {
            CircularProgressIndicator(color = AccentColor)
        } else {
            CloudThumb(item = item, backend = backend, albumDir = albumDir, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun CloudThumb(
    item: Backend.RemoteItem,
    backend: Backend,
    albumDir: File,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(item.id, item.imageName) { mutableStateOf<Bitmap?>(null) }
    var attempted by remember(item.id, item.imageName) { mutableStateOf(false) }
    LaunchedEffect(item.id, item.imageName) {
        bitmap = withContext(Dispatchers.IO) {
            loadCloudThumb(backend, albumDir, item)
        }
        attempted = true
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.displayName(),
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else if (attempted) {
        Box(
            modifier = modifier.background(Color.White.copy(alpha = 0.04f)),
            contentAlignment = Alignment.Center
        ) {
            Text("—", color = Color.White.copy(alpha = 0.3f), fontSize = 18.sp)
        }
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Color.White.copy(alpha = 0.5f),
                strokeWidth = 2.dp
            )
        }
    }
}

private fun loadCloudThumb(
    backend: Backend,
    albumDir: File,
    item: Backend.RemoteItem
): Bitmap? {
    val name = item.imageName ?: return null
    if (name.isEmpty() || "null".equals(name, ignoreCase = true)) return null
    val thumb = File(albumDir, "th_${item.id}.jpg")
    if (thumb.exists() && thumb.length() > 0) {
        return ImageKit.decodeSampledOriented(thumb, 360)
    }
    val full = ensureCloudImageFile(backend, albumDir, item) ?: return null
    val bitmap = ImageKit.decodeSampledOriented(full, 360) ?: return null
    try {
        FileOutputStream(thumb).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }
    } catch (_: Throwable) {
    }
    return bitmap
}

private fun ensureCloudImageFile(
    backend: Backend,
    albumDir: File,
    item: Backend.RemoteItem
): File? {
    val name = item.imageName ?: return null
    if (name.isEmpty() || "null".equals(name, ignoreCase = true)) return null
    val full = File(albumDir, "b_${item.id}.jpg")
    if (full.exists() && full.length() > 0) return full
    val path = if (name.startsWith("/")) name else "/f/$name"
    if (backend.downloadFresh(path, full) <= 0) {
        full.delete()
        // 兜底：尝试普通下载
        if (backend.download(path, full) <= 0) {
            full.delete()
            return null
        }
    }
    return if (full.exists() && full.length() > 0) full else null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CloudPrintPreviewDialog(
    mode: String,
    items: List<Backend.RemoteItem>,
    backend: Backend,
    albumDir: File,
    onDismiss: () -> Unit,
    onSubmitted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var paper by remember(mode) { mutableStateOf("4x6") }
    var marginMm by remember(mode) { mutableIntStateOf(0) }
    var idSize by remember(mode) { mutableStateOf("1") }
    var copies by remember(mode) { mutableIntStateOf(1) }
    var borderCustom by remember(mode) { mutableStateOf(false) }
    var borderText by remember(mode) { mutableStateOf("") }
    var borderFont by remember(mode) { mutableStateOf("sans") }
    var borderSize by remember(mode) { mutableIntStateOf(100) }
    var layout by remember { mutableStateOf<Backend.PrintLayout?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    val itemIds = remember(items, mode) { items.map { it.id } }
    val title = when (mode) {
        "idphoto" -> "证件照打印"
        "sheet" -> "拼版打印"
        else -> "单张打印预览"
    }

    suspend fun loadLayout() {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            try {
                backend.fetchPrintLayout(mode, itemIds, paper, idSize, marginMm, borderCustom, borderText, borderFont, borderSize)
            } catch (t: Throwable) {
                error = t.message ?: "加载失败"
                null
            }
        }
        layout = result
        loading = false
    }

    LaunchedEffect(mode, itemIds, paper, idSize, marginMm, borderCustom, borderText, borderFont, borderSize) {
        loadLayout()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E1E1E),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(
                        text = when (mode) {
                            "idphoto" -> "4×6 · 300dpi"
                            "sheet" -> "${paperLabel(paper)} · 拼版"
                            else -> paperLabel(paper)
                        },
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 预览（放在纸张选项上面）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF111111)),
                    contentAlignment = Alignment.Center
                ) {
                    val l = layout
                    when {
                        loading && l == null -> CircularProgressIndicator(color = AccentColor)
                        l != null && l.slots.isNotEmpty() -> {
                            PrintLayoutPreview(
                                layout = l,
                                items = items,
                                backend = backend,
                                albumDir = albumDir,
                                fill = mode == "idphoto" || marginMm < 0
                            )
                        }
                        else -> {
                            if (items.size == 1) {
                                CloudFullPreview(item = items.first(), backend = backend, albumDir = albumDir, modifier = Modifier.fillMaxSize())
                            } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(3),
                                    modifier = Modifier.fillMaxSize().padding(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    itemsIndexed(items) { _, item ->
                                        CloudThumb(item = item, backend = backend, albumDir = albumDir, modifier = Modifier.aspectRatio(1f).clip(RoundedCornerShape(4.dp)))
                                    }
                                }
                            }
                        }
                    }
                }

                if (error != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(error ?: "", color = Color(0xFFFFB4A9), fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 纸张
                Text("纸张", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionChip("4×6", selected = paper == "4x6") { paper = "4x6" }
                    OptionChip("5×7", selected = paper == "5x7") { paper = "5x7" }
                    OptionChip("A4", selected = paper == "a4") { paper = "a4" }
                    OptionChip("A5", selected = paper == "a5") { paper = "a5" }
                }

                Spacer(modifier = Modifier.height(10.dp))
                if (mode == "idphoto") {
                    Text("证件照规格", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OptionChip("1寸", selected = idSize == "1") { idSize = "1" }
                        OptionChip("2寸", selected = idSize == "2") { idSize = "2" }
                        OptionChip("混合", selected = idSize == "mixed") { idSize = "mixed" }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (idSize) {
                            "2" -> "模板：2寸 8张（4×2）"
                            "mixed" -> "模板：2寸 3张 + 1寸 8张"
                            else -> "模板：1寸 12张（3×4）"
                        },
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 12.sp
                    )
                } else {
                    Text("边距", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OptionChip("无边距", selected = marginMm == 0) { marginMm = 0 }
                        OptionChip("3mm", selected = marginMm == 3) { marginMm = 3 }
                        OptionChip("铺满", selected = marginMm == -1) { marginMm = -1 }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("份数", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    OptionChip("-", selected = false) { if (copies > 1) copies-- }
                    Text("$copies", color = Color.White, fontSize = 14.sp)
                    OptionChip("+", selected = false) { if (copies < 99) copies++ }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("共 ${items.size} 张", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp)
                }

                if (mode != "idphoto") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("边框文字", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.weight(1f))
                        androidx.compose.material3.Switch(
                            checked = borderCustom,
                            onCheckedChange = { borderCustom = it }
                        )
                    }
                    if (borderCustom) {
                        Spacer(modifier = Modifier.height(6.dp))
                        androidx.compose.material3.OutlinedTextField(
                            value = borderText,
                            onValueChange = { borderText = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("边框文字") }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OptionChip("无衬线", selected = borderFont == "sans") { borderFont = "sans" }
                            OptionChip("衬线", selected = borderFont == "serif") { borderFont = "serif" }
                            OptionChip("等宽", selected = borderFont == "mono") { borderFont = "mono" }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("字号", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                            OptionChip("-", selected = false) { borderSize = (borderSize - 10).coerceAtLeast(50) }
                            Text("${borderSize}%", color = Color.White, fontSize = 14.sp)
                            OptionChip("+", selected = false) { borderSize = (borderSize + 10).coerceAtMost(200) }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    androidx.compose.material3.TextButton(onClick = onDismiss) {
                        Text("取消", color = Color.White.copy(alpha = 0.8f))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    androidx.compose.material3.Button(
                        enabled = !submitting && items.isNotEmpty(),
                        onClick = {
                            submitting = true
                            scope.launch {
                                val err = withContext(Dispatchers.IO) {
                                    if (mode == "photo") {
                                        val errors = itemIds.mapNotNull { id ->
                                            backend.requestPrint(id, "")
                                        }
                                        if (errors.isEmpty()) null else errors.first()
                                    } else {
                                        backend.submitPrintJob(mode, itemIds, paper, idSize, marginMm, copies, "", borderCustom, borderText, borderFont, borderSize)
                                    }
                                }
                                submitting = false
                                if (err != null) {
                                    error = err
                                    Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, "已提交打印申请", Toast.LENGTH_SHORT).show()
                                    onSubmitted()
                                }
                            }
                        }
                    ) {
                        Text(if (submitting) "提交中..." else "提交打印")
                    }
                }
            }
        }
    }
}

private fun paperLabel(p: String): String = when (p.lowercase()) {
    "4x6" -> "4×6"
    "5x7" -> "5×7"
    "a4" -> "A4"
    "a5" -> "A5"
    "a6" -> "A6"
    else -> p
}

@Composable
private fun OptionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) AccentColor.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) AccentColor else Color.White.copy(alpha = 0.8f),
            fontSize = 13.sp
        )
    }
}

@Composable
private fun PrintLayoutPreview(
    layout: Backend.PrintLayout,
    items: List<Backend.RemoteItem>,
    backend: Backend,
    albumDir: File,
    fill: Boolean
) {
    val itemMap = remember(items) { items.associateBy { it.id } }
    val aspect = if (layout.width > 0 && layout.height > 0) layout.width.toFloat() / layout.height.toFloat() else 1.5f
    Box(
        modifier = Modifier
            .aspectRatio(aspect)
            .fillMaxSize()
            .background(Color.White)
    ) {
        // absolute placement using Layout
        androidx.compose.ui.layout.Layout(
            content = {
                layout.slots.forEach { slot ->
                    val item = itemMap[slot.itemId] ?: items.getOrNull(slot.image)
                    if (item != null) {
                        PrintSlotPhoto(
                            item = item,
                            rotate = if (slot.rotate != 0) slot.rotate else slot.autoRotate,
                            fill = fill,
                            backend = backend,
                            albumDir = albumDir,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Color.LightGray))
                    }
                }
            }
        ) { measurables, constraints ->
            val pw = constraints.maxWidth
            val ph = constraints.maxHeight
            val placeables = measurables.mapIndexed { index, measurable ->
                val slot = layout.slots[index]
                val sw = (slot.w / layout.width * pw).toInt().coerceAtLeast(1)
                val sh = (slot.h / layout.height * ph).toInt().coerceAtLeast(1)
                measurable.measure(androidx.compose.ui.unit.Constraints.fixed(sw, sh))
            }
            layout(pw, ph) {
                placeables.forEachIndexed { index, placeable ->
                    val slot = layout.slots[index]
                    val x = (slot.x / layout.width * pw).toInt()
                    val y = (slot.y / layout.height * ph).toInt()
                    placeable.place(x, y)
                }
            }
        }
    }
}

/**
 * 打印版式里的单格照片：先按服务端给出（或槽位自动）的角度旋转，再按打印规则
 * 铺满（证件照 / 无边距）或等比留白（其余）。
 */
@Composable
private fun PrintSlotPhoto(
    item: Backend.RemoteItem,
    rotate: Int,
    fill: Boolean,
    backend: Backend,
    albumDir: File,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(item.id, item.imageName, rotate) { mutableStateOf<Bitmap?>(null) }
    var attempted by remember(item.id, item.imageName, rotate) { mutableStateOf(false) }
    LaunchedEffect(item.id, item.imageName, rotate) {
        bitmap = withContext(Dispatchers.IO) {
            val src = loadCloudThumb(backend, albumDir, item) ?: return@withContext null
            val degrees = ((rotate % 360) + 360) % 360
            if (degrees == 0) return@withContext src
            try {
                val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
                Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            } catch (_: Throwable) {
                src
            }
        }
        attempted = true
    }
    val bmp = bitmap
    when {
        bmp != null -> Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.displayName(),
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
            modifier = modifier
        )
        attempted -> Box(
            modifier = modifier.background(Color.LightGray),
            contentAlignment = Alignment.Center
        ) {
            Text("—", color = Color.White.copy(alpha = 0.4f), fontSize = 16.sp)
        }
        else -> Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Color.White.copy(alpha = 0.5f),
                strokeWidth = 2.dp
            )
        }
    }
}
