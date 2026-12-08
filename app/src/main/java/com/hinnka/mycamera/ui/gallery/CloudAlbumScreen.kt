package com.hinnka.mycamera.ui.gallery

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.dimerry.artrack.Backend
import com.dimerry.artrack.ImageKit
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudPhotoDetailScreen(
    items: List<Backend.RemoteItem>,
    initialIndex: Int,
    backend: Backend,
    albumDir: File,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit = {},
    onChanged: () -> Unit = {},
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
    var downloading by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<Backend.RemoteItem?>(null) }
    var renameText by remember { mutableStateOf("") }
    var renameBusy by remember { mutableStateOf(false) }
    var shareBusy by remember { mutableStateOf(false) }
    var shareUrl by remember { mutableStateOf<String?>(null) }
    var showMoreActions by remember { mutableStateOf(false) }

    val current = items.getOrNull(pagerState.currentPage)

    // 服务端按角色鉴权：owner/admin 可分享删除，家庭 owner/editor 可打印改图。
    // 列表接口不带权限字段，这里用 ownerId + 家庭角色推导，避免把必然 403 的按钮亮出来。
    val selfId = remember { backend.userId() }
    val isAdmin = remember { backend.isAdmin() }
    var familyRoles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(current?.familyId) {
        val fid = current?.familyId ?: return@LaunchedEffect
        if (fid.isEmpty() || familyRoles.containsKey(fid)) return@LaunchedEffect
        val families = withContext(Dispatchers.IO) {
            runCatching { backend.families() }.getOrDefault(emptyList())
        }
        familyRoles = familyRoles + families.filter { it.id == fid }.associate { it.id to it.role }
    }
    val familyRole = current?.familyId?.let { familyRoles[it] } ?: ""
    val canManage = current != null && (isAdmin || current.ownerId == selfId)
    val canWrite = canManage ||
            familyRole.equals("owner", ignoreCase = true) ||
            familyRole.equals("editor", ignoreCase = true)

    fun savePhoto(target: Backend.RemoteItem) {
        if (downloading != null) return
        downloading = "photo"
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val src = ensureCloudImageFile(backend, albumDir, target) ?: return@withContext false
                CloudMediaExport.save(context, src, target.displayName(), false)
            }
            downloading = null
            Toast.makeText(
                context,
                if (ok) "照片已保存到系统相册" else "保存照片失败",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun saveVideo(target: Backend.RemoteItem) {
        if (downloading != null) return
        downloading = "video"
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val src = ensureCloudVideoFile(backend, albumDir, target) ?: return@withContext false
                CloudMediaExport.save(context, src, target.displayName(), true)
            }
            downloading = null
            Toast.makeText(
                context,
                if (ok) "视频已保存到系统相册" else "保存视频失败（服务端可能还在转码）",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun startShare(target: Backend.RemoteItem) {
        if (shareBusy) return
        shareBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { backend.createShare(target.id) }.getOrNull()
            }
            shareBusy = false
            if (result == null) {
                Toast.makeText(context, "生成分享链接失败", Toast.LENGTH_LONG).show()
            } else {
                shareUrl = result.url
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = current?.displayName() ?: "",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.88f)
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0E0E0E))
                    .navigationBarsPadding()
            ) {
                current?.let {
                    CloudDetailInfo(
                        item = it,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CloudCircleAction(
                        icon = Icons.Default.Share,
                        description = "分享",
                        enabled = current != null && !shareBusy && canManage,
                        loading = shareBusy,
                        onClick = { current?.let { startShare(it) } }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CloudCircleAction(
                            icon = AppIcons.Print,
                            description = "打印",
                            enabled = current != null && canWrite,
                            onClick = { current?.let(onPrint) }
                        )
                        CloudCircleAction(
                            icon = AppIcons.Download,
                            description = "下载照片",
                            enabled = current != null && downloading == null,
                            loading = downloading == "photo",
                            onClick = { current?.let { savePhoto(it) } }
                        )
                        CloudCircleAction(
                            icon = Icons.Default.Edit,
                            description = "重命名",
                            enabled = current != null && canWrite,
                            onClick = {
                                current?.let {
                                    renameTarget = it
                                    renameText = it.title.ifBlank { it.displayName() }
                                }
                            }
                        )
                        CloudCircleAction(
                            icon = Icons.Default.Delete,
                            description = "移入回收站",
                            tint = Color(0xFFFF6B6B),
                            enabled = current != null && canManage,
                            onClick = {
                                val target = current ?: return@CloudCircleAction
                                scope.launch {
                                    val err = withContext(Dispatchers.IO) {
                                        try { backend.deleteItem(target.id) } catch (t: Throwable) {
                                            t.message ?: "error"
                                        }
                                    }
                                    if (err != null) {
                                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                    } else {
                                        Toast.makeText(context, "已移入回收站", Toast.LENGTH_SHORT).show()
                                        onDeleted()
                                        onDismiss()
                                    }
                                }
                            }
                        )
                    }
                    CloudCircleAction(
                        icon = AppIcons.MoreHoriz,
                        description = "更多",
                        enabled = current != null,
                        onClick = { showMoreActions = true }
                    )
                }
            }
        },
        containerColor = Color.Black
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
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
        }
    }

    val moreItem = current
    if (showMoreActions && moreItem != null) {
        Dialog(onDismissRequest = { showMoreActions = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF1E1E1E),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    Text(
                        text = "更多操作",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                    if (moreItem.hasVideo()) {
                        CloudSheetAction("下载视频", enabled = downloading == null) {
                            showMoreActions = false
                            saveVideo(moreItem)
                        }
                        CloudSheetAction("播放视频") {
                            showMoreActions = false
                            onPlayVideo(moreItem)
                        }
                        CloudSheetAction("更换视频", enabled = canWrite) {
                            showMoreActions = false
                            onChangeVideo(moreItem)
                        }
                    } else {
                        CloudSheetAction("上传视频", enabled = canWrite) {
                            showMoreActions = false
                            onChangeVideo(moreItem)
                        }
                    }
                    CloudSheetAction("取消") { showMoreActions = false }
                }
            }
        }
    }

    val target = renameTarget
    if (target != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!renameBusy) renameTarget = null },
            title = { Text("重命名作品") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { if (it.length <= 120) renameText = it },
                    singleLine = true,
                    label = { Text("新的作品名称") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !renameBusy && renameText.isNotBlank(),
                    onClick = {
                        renameBusy = true
                        scope.launch {
                            val err = withContext(Dispatchers.IO) {
                                try { backend.renameItem(target.id, renameText) } catch (t: Throwable) {
                                    t.message ?: "重命名失败"
                                }
                            }
                            renameBusy = false
                            if (err != null) {
                                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                            } else {
                                renameTarget = null
                                Toast.makeText(context, "已重命名", Toast.LENGTH_SHORT).show()
                                onChanged()
                            }
                        }
                    }
                ) { Text(if (renameBusy) "保存中…" else "保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    val url = shareUrl
    if (url != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { shareUrl = null },
            title = { Text("分享链接") },
            text = {
                Column {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(url, color = Color.White, fontSize = 13.sp)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "7 天内有效，不限访问次数；对方打开后可查看照片和视频。",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("分享链接", url))
                    Toast.makeText(context, "链接已复制", Toast.LENGTH_SHORT).show()
                    shareUrl = null
                }) { Text("复制链接") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, url)
                        }
                        context.startActivity(android.content.Intent.createChooser(send, "分享链接"))
                        shareUrl = null
                    }) { Text("系统分享") }
                    TextButton(onClick = { shareUrl = null }) { Text("关闭") }
                }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }
}

@Composable
private fun CloudCircleAction(
    icon: ImageVector,
    description: String,
    tint: Color = Color.White,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.10f),
        modifier = Modifier.size(44.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = AccentColor,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = description,
                    tint = if (enabled) tint else tint.copy(alpha = 0.35f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun CloudSheetAction(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (enabled) Color.White else Color.White.copy(alpha = 0.35f),
        fontSize = 15.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    )
}

@Composable
private fun CloudDetailInfo(item: Backend.RemoteItem, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        val parts = mutableListOf<String>()
        formatCloudDate(item.createdAt)?.let { parts.add(it) }
        if (item.sizeBytes > 0) parts.add(formatCloudBytes(item.sizeBytes))
        if (item.width > 0 && item.height > 0) parts.add("${item.width}×${item.height}")
        if (parts.isNotEmpty()) {
            Text(
                text = parts.joinToString(" · "),
                color = Color.White.copy(alpha = 0.70f),
                fontSize = 12.sp
            )
        }
        if (item.note.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.note,
                color = Color.White.copy(alpha = 0.70f),
                fontSize = 12.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        val status = item.status.lowercase()
        if (status == "processing") {
            Spacer(modifier = Modifier.height(2.dp))
            Text("视频处理中…", color = Color(0xFFFFCC80), fontSize = 11.sp)
        } else if (status == "failed") {
            Spacer(modifier = Modifier.height(2.dp))
            Text("视频处理失败", color = Color(0xFFFFB4A9), fontSize = 11.sp)
        }
    }
}

private fun formatCloudDate(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    return runCatching {
        java.time.OffsetDateTime.parse(text)
            .atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }.getOrElse {
        text.take(16).replace('T', ' ')
    }
}

private fun formatCloudBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024.0 && unit < units.size - 1) {
        value /= 1024.0
        unit++
    }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
}

private fun ensureCloudVideoFile(
    backend: Backend,
    albumDir: File,
    item: Backend.RemoteItem
): File? {
    val name = item.videoName ?: return null
    if (name.isEmpty() || "null".equals(name, ignoreCase = true)) return null
    val ext = name.substringAfterLast('.', "mp4").lowercase()
        .takeIf { it.matches(Regex("[a-z0-9]{1,5}")) } ?: "mp4"
    val out = File(albumDir, "v_${item.id}.$ext")
    val mark = File(albumDir, "v_${item.id}.server")
    val expected = item.videoName ?: ""
    if (out.exists() && out.length() > 0) {
        // 有标记时必须是同一个视频；没标记的旧缓存按当前视频名补标记。
        val marked = if (mark.exists()) mark.readText().trim() else expected
        if (marked == expected) return out
        out.delete()
    }
    val path = if (name.startsWith("/")) name else "/f/$name"
    if (backend.download(path, out) <= 0) {
        out.delete()
        return null
    }
    runCatching { mark.writeText(expected) }
    return if (out.exists() && out.length() > 0) out else null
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
    var borderFont by remember(mode) { mutableStateOf("") }
    var borderFonts by remember(mode) { mutableStateOf<List<Backend.BorderFont>>(emptyList()) }
    var borderFontsLoaded by remember(mode) { mutableStateOf(false) }
    var borderFontsError by remember(mode) { mutableStateOf<String?>(null) }
    var borderSize by remember(mode) { mutableIntStateOf(12) }
    var layout by remember { mutableStateOf<Backend.PrintLayout?>(null) }
    var loading by remember { mutableStateOf(true) }
    var layoutError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    // 打印机 / 能力 / 打印默认值
    var printers by remember { mutableStateOf<List<Backend.Printer>>(emptyList()) }
    var caps by remember { mutableStateOf<Backend.PrinterCaps?>(null) }
    var quality by remember(mode) { mutableStateOf("high") }
    var colorMode by remember(mode) { mutableStateOf("color") }
    var mediaType by remember(mode) { mutableStateOf("photo") }
    var appliedDefaults by remember(mode) { mutableStateOf(false) }

    val itemIds = remember(items, mode) { items.map { it.id } }
    // 每张源照片一份微调；同一张照片的多个副本共用（与 Web 一致）。
    var transforms by remember(mode, itemIds) {
        mutableStateOf(List(itemIds.size) { Backend.PhotoTransform() })
    }
    var activeIndex by remember(mode) { mutableIntStateOf(0) }
    val activeTransform = transforms.getOrNull(activeIndex) ?: Backend.PhotoTransform()

    val idphotoMax = when (idSize) {
        "2" -> 8
        "mixed" -> 3
        else -> 12
    }
    val tooMany = when (mode) {
        "idphoto" -> items.size > idphotoMax
        "sheet" -> items.size > 9
        "photo" -> items.size != 1
        else -> false
    }
    val tooManyText = when {
        mode == "photo" -> "单张打印只能选择 1 张照片"
        mode == "sheet" -> "拼版打印最多选择 9 张照片"
        mode == "idphoto" -> "已选 ${items.size} 张，超过当前模板的 $idphotoMax 个位置"
        else -> ""
    }
    val title = when (mode) {
        "idphoto" -> "证件照打印"
        "sheet" -> "拼版打印"
        else -> "单张打印预览"
    }

    LaunchedEffect(mode) {
        val defaults = withContext(Dispatchers.IO) {
            runCatching { backend.printDefaults() }.getOrNull()
        }
        if (defaults != null && !appliedDefaults) {
            appliedDefaults = true
            paper = defaults.paper
            marginMm = defaults.marginMm
            quality = defaults.quality
            colorMode = defaults.colorMode
            mediaType = defaults.mediaType
        }
        printers = withContext(Dispatchers.IO) {
            runCatching { backend.printers() }.getOrDefault(emptyList())
        }
    }

    // 只展示服务端真实提供的字体：旧版服务端没有该接口时不显示任何字体选项。
    LaunchedEffect(mode) {
        val result = withContext(Dispatchers.IO) {
            runCatching { backend.borderFonts() }
        }
        borderFontsLoaded = true
        result.onSuccess { fonts ->
            borderFonts = fonts
            if (fonts.isEmpty()) {
                borderFont = ""
                borderFontsError = context.getString(R.string.print_fonts_empty)
            } else {
                borderFontsError = null
                if (fonts.none { it.id == borderFont }) borderFont = fonts.first().id
            }
        }.onFailure {
            borderFonts = emptyList()
            borderFont = ""
            borderFontsError = context.getString(R.string.print_fonts_load_failed)
        }
    }

    // 打印预览固定使用服务端默认打印机（用户要求隐藏打印机选择）；
    // 仍读取默认打印机能力来显示质量/颜色/纸张类型。
    val effectivePrinterId = printers.firstOrNull { it.isDefault }?.id
        ?: printers.firstOrNull()?.id
    LaunchedEffect(effectivePrinterId) {
        if (effectivePrinterId == null) {
            caps = null
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { backend.printerCaps(effectivePrinterId) }.getOrNull()
        }
        caps = loaded
        if (loaded != null) {
            if (loaded.quality.isNotEmpty() && loaded.quality.none { it == quality }) quality = loaded.quality.first()
            if (loaded.colorModes.isNotEmpty() && loaded.colorModes.none { it == colorMode }) colorMode = loaded.colorModes.first()
            if (loaded.mediaTypes.isNotEmpty() && loaded.mediaTypes.none { it.value == mediaType }) mediaType = loaded.mediaTypes.first().value
        }
    }

    suspend fun loadLayout() {
        loading = true
        layoutError = null
        val result = withContext(Dispatchers.IO) {
            try {
                backend.fetchPrintLayout(mode, itemIds, paper, idSize, marginMm, borderCustom, borderText, borderFont, borderSize)
            } catch (t: Throwable) {
                layoutError = t.message ?: "加载失败"
                null
            }
        }
        layout = result
        loading = false
    }

    LaunchedEffect(mode, itemIds, paper, idSize, marginMm, borderCustom, borderText, borderFont, borderSize) {
        // 叠字/滑块会连续触发：250ms 去抖，避免每敲一个字都打一次版式请求。
        kotlinx.coroutines.delay(250)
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
                        .height(300.dp)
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
                                fill = mode == "idphoto" || marginMm < 0,
                                transforms = transforms,
                                activeIndex = activeIndex,
                                onSelect = { index ->
                                    if (index in items.indices) activeIndex = index
                                },
                                onGesture = { zoom, dx, dy ->
                                    if (activeIndex in transforms.indices) {
                                        val t = transforms[activeIndex].copy()
                                        t.scale = (t.scale * zoom).coerceIn(0.5f, 2.5f)
                                        t.x = (t.x - dx).coerceIn(-1f, 1f)
                                        t.y = (t.y - dy).coerceIn(-1f, 1f)
                                        transforms = transforms.toMutableList().also { it[activeIndex] = t }
                                    }
                                }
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

                if (layoutError != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(layoutError ?: "", color = Color(0xFFFFB4A9), fontSize = 12.sp)
                }
                if (tooMany) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(tooManyText, color = Color(0xFFFFB4A9), fontSize = 12.sp)
                }
                if (error != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(error ?: "", color = Color(0xFFFFB4A9), fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(12.dp))

                Spacer(modifier = Modifier.height(10.dp))
                if (mode == "idphoto") {
                    Text("纸张：4×6（证件照固定）", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                } else {
                    SectionLabel("纸张")
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OptionChip("4×6", selected = paper == "4x6") { paper = "4x6" }
                        OptionChip("5×7", selected = paper == "5x7") { paper = "5x7" }
                        OptionChip("A4", selected = paper == "a4") { paper = "a4" }
                        OptionChip("A5", selected = paper == "a5") { paper = "a5" }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                if (mode == "idphoto") {
                    SectionLabel("证件照规格")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OptionChip("1寸", selected = idSize == "1") { idSize = "1" }
                        OptionChip("2寸", selected = idSize == "2") { idSize = "2" }
                        OptionChip("混合", selected = idSize == "mixed") { idSize = "mixed" }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (idSize) {
                            "2" -> "模板：2寸 8张（4×2），最多选 8 张；选中照片平均分配位置"
                            "mixed" -> "模板：2寸 3张 + 1寸 8张，最多选 3 张；选中照片平均分配位置"
                            else -> "模板：1寸 12张（3×4），最多选 12 张；选中照片平均分配位置"
                        },
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 12.sp
                    )
                } else {
                    SectionLabel("边距")
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OptionChip("无边距", selected = marginMm == 0 && !borderCustom) {
                            borderCustom = false
                            marginMm = 0
                        }
                        OptionChip("3mm", selected = marginMm == 3 && !borderCustom) {
                            borderCustom = false
                            marginMm = 3
                        }
                        OptionChip("铺满", selected = marginMm == -1 && !borderCustom) {
                            borderCustom = false
                            marginMm = -1
                        }
                        if (mode == "photo") {
                            OptionChip("自定义边框", selected = borderCustom) {
                                borderCustom = true
                                marginMm = 3
                                if (borderText.isBlank()) borderText = items.firstOrNull()?.displayName() ?: ""
                                borderSize = 12
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("份数", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    OptionChip("-", selected = false) { if (copies > 1) copies-- }
                    Text("$copies", color = Color.White, fontSize = 14.sp)
                    OptionChip("+", selected = false) { if (copies < 20) copies++ }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("共 ${items.size} 张 · 每张相纸排版相同", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
                }

                val c = caps
                if (c != null && c.available) {
                    if (c.quality.size > 1) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("打印质量")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            c.quality.forEach { q ->
                                OptionChip(qualityLabel(q), selected = quality == q) { quality = q }
                            }
                        }
                    }
                    if (c.colorModes.size > 1) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("颜色")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            c.colorModes.forEach { cm ->
                                OptionChip(if (cm == "monochrome") "黑白" else "彩色", selected = colorMode == cm) { colorMode = cm }
                            }
                        }
                    }
                    if (c.mediaTypes.size > 1) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SectionLabel("纸张类型")
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            c.mediaTypes.forEach { mt ->
                                OptionChip(mt.label, selected = mediaType == mt.value) { mediaType = mt.value }
                            }
                        }
                    }
                    if (marginMm <= 0 && c.borderless.none { it.equals(paper, ignoreCase = true) }) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "这台打印机不支持该纸张的无边距，实际打印会保留边距；可改选 3mm 边距。",
                            color = Color(0xFFFFCC80),
                            fontSize = 11.sp
                        )
                    }
                    if (c.message != null && c.message!!.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(c.message ?: "", color = Color(0xFFFFB4A9), fontSize = 11.sp)
                    }
                } else if (c != null && c.message != null && c.message!!.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(c.message ?: "", color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
                }

                if (mode == "photo" && borderCustom) {
                    Spacer(modifier = Modifier.height(10.dp))
                    SectionLabel("边框文字")
                    OutlinedTextField(
                        value = borderText,
                        onValueChange = { borderText = it.take(60) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("边框文字") }
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    when {
                        !borderFontsLoaded -> {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    color = AccentColor,
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = stringResource(R.string.print_fonts_loading),
                                    color = Color.White.copy(alpha = 0.55f),
                                    fontSize = 12.sp
                                )
                            }
                        }

                        borderFonts.isEmpty() -> {
                            Text(
                                text = borderFontsError
                                    ?: stringResource(R.string.print_fonts_empty),
                                color = Color(0xFFFFCC80),
                                fontSize = 11.sp
                            )
                        }

                        else -> {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                borderFonts.forEach { font ->
                                    OptionChip(
                                        label = font.label,
                                        selected = borderFont == font.id
                                    ) {
                                        borderFont = font.id
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("字号", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                        OptionChip("-", selected = false) { borderSize = (borderSize - 2).coerceAtLeast(6) }
                        Text("${borderSize}pt", color = Color.White, fontSize = 14.sp)
                        OptionChip("+", selected = false) { borderSize = (borderSize + 2).coerceAtMost(72) }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "文字显示在照片下方白边内；默认边距 3mm，底部会按字号自动加高。",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }

                // 每张照片的旋转 / 缩放 / 平移
                Spacer(modifier = Modifier.height(12.dp))
                SectionLabel("照片微调")
                if (items.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items.forEachIndexed { index, item ->
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (index == activeIndex) AccentColor.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.06f))
                                    .clickable { activeIndex = index }
                            ) {
                                CloudThumb(
                                    item = item,
                                    backend = backend,
                                    albumDir = albumDir,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Text(
                                    text = "${index + 1}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .background(Color.Black.copy(alpha = 0.55f))
                                        .padding(horizontal = 3.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Text(
                    text = "当前：${items.getOrNull(activeIndex)?.displayName() ?: ""}",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OptionChip("自动", selected = activeTransform.rotate == null) {
                        val t = activeTransform.copy().also { it.rotate = null }
                        transforms = transforms.toMutableList().also { it[activeIndex] = t }
                    }
                    listOf(0, 90, 180, 270).forEach { deg ->
                        OptionChip("${deg}°", selected = activeTransform.rotate == deg) {
                            val t = activeTransform.copy().also { it.rotate = deg }
                            transforms = transforms.toMutableList().also { it[activeIndex] = t }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                TransformSlider("缩放", activeTransform.scale, 0.5f..2.5f, "%.2f") { v ->
                    val t = activeTransform.copy().also { it.scale = v }
                    transforms = transforms.toMutableList().also { it[activeIndex] = t }
                }
                TransformSlider("左右", activeTransform.x, -1f..1f, "%.2f") { v ->
                    val t = activeTransform.copy().also { it.x = v }
                    transforms = transforms.toMutableList().also { it[activeIndex] = t }
                }
                TransformSlider("上下", activeTransform.y, -1f..1f, "%.2f") { v ->
                    val t = activeTransform.copy().also { it.y = v }
                    transforms = transforms.toMutableList().also { it[activeIndex] = t }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        transforms = transforms.toMutableList().also { it[activeIndex] = Backend.PhotoTransform() }
                    }) {
                        Text("重置", color = Color.White.copy(alpha = 0.8f))
                    }
                }
                Text(
                    "预览框内：单指/鼠标拖动平移，双指缩放；点击缩略图或预览里的照片切换当前照片。",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 11.sp
                )

                Spacer(modifier = Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = Color.White.copy(alpha = 0.8f))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        enabled = !submitting && items.isNotEmpty() && !tooMany && layoutError == null && layout?.slots?.isNotEmpty() == true,
                        onClick = {
                            submitting = true
                            error = null
                            scope.launch {
                                val err = withContext(Dispatchers.IO) {
                                    backend.submitPrintJob(
                                        mode, itemIds, paper, idSize, marginMm, copies, "",
                                        borderCustom && mode == "photo", borderText, borderFont, borderSize,
                                        transforms, null, quality, colorMode, mediaType
                                    )
                                }
                                submitting = false
                                if (err != null) {
                                    error = err
                                    Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, "已提交打印申请，等待管理员确认", Toast.LENGTH_SHORT).show()
                                    onSubmitted()
                                }
                            }
                        }
                    ) {
                        Text(if (submitting) "提交中..." else "提交打印申请")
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
private fun SectionLabel(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
    Spacer(modifier = Modifier.height(4.dp))
}

@Composable
private fun TransformSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: String,
    onChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.width(42.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = String.format(java.util.Locale.US, format, value),
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 11.sp,
            modifier = Modifier.width(42.dp),
            textAlign = TextAlign.End
        )
    }
}

private fun qualityLabel(value: String): String = when (value) {
    "draft" -> "草稿"
    "normal" -> "标准"
    "high" -> "高"
    else -> value
}

@Composable
private fun PrintLayoutPreview(
    layout: Backend.PrintLayout,
    items: List<Backend.RemoteItem>,
    backend: Backend,
    albumDir: File,
    fill: Boolean,
    transforms: List<Backend.PhotoTransform>,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    onGesture: (zoom: Float, dx: Float, dy: Float) -> Unit
) {
    val itemMap = remember(items) { items.associateBy { it.id } }
    val aspect = if (layout.width > 0 && layout.height > 0) layout.width.toFloat() / layout.height.toFloat() else 1.5f
    Box(
        modifier = Modifier
            .aspectRatio(aspect)
            .fillMaxSize()
            .background(Color.White)
            .pointerInput(activeIndex, layout.slots.size) {
                detectTransformGestures { _, pan, zoom, _ ->
                    onGesture(
                        zoom,
                        pan.x / size.width.coerceAtLeast(1) * 2f,
                        pan.y / size.height.coerceAtLeast(1) * 2f
                    )
                }
            }
    ) {
        // absolute placement using Layout
        androidx.compose.ui.layout.Layout(
            content = {
                layout.slots.forEach { slot ->
                    val byId = if (!slot.itemId.isNullOrEmpty()) {
                        items.indexOfFirst { it.id == slot.itemId }
                    } else {
                        -1
                    }
                    val index = if (byId >= 0) byId else slot.image
                    val item = items.getOrNull(index) ?: itemMap[slot.itemId]
                    if (item != null && index in items.indices) {
                        val t = transforms.getOrNull(index) ?: Backend.PhotoTransform()
                        PrintSlotPhoto(
                            item = item,
                            rotate = t.rotate ?: slot.autoRotate,
                            fill = fill,
                            scale = t.scale,
                            offsetX = t.x,
                            offsetY = t.y,
                            selected = index == activeIndex,
                            backend = backend,
                            albumDir = albumDir,
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable { onSelect(index) }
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
        layout.border?.let { border ->
            if (border.text.isNotBlank() && layout.width > 0 && layout.height > 0) {
                BorderOverlayLayer(
                    border = border,
                    width = layout.width,
                    height = layout.height,
                    backend = backend,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * 服务端渲染的透明边框文字层。与最终打印使用同一字体、字号和位置，
 * 不在 App 里用系统字体模拟，也不需要把整套 CJK 字体打进 APK。
 */
@Composable
private fun BorderOverlayLayer(
    border: Backend.BorderInfo,
    width: Int,
    height: Int,
    backend: Backend,
    modifier: Modifier = Modifier
) {
    var file by remember(border.text, border.font, border.sizePt, width, height) {
        mutableStateOf<File?>(null)
    }
    var attempted by remember(border.text, border.font, border.sizePt, width, height) {
        mutableStateOf(false)
    }
    LaunchedEffect(border.text, border.font, border.sizePt, width, height) {
        file = withContext(Dispatchers.IO) {
            backend.borderOverlayFile(
                border.text,
                border.font,
                border.sizePt,
                width,
                height,
                150
            )
        }
        attempted = true
    }
    val overlay = file
    if (overlay != null) {
        AsyncImage(
            model = overlay,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = modifier
        )
    } else if (!attempted) {
        Spacer(modifier = modifier)
    }
}

/**
 * 打印版式里的单格照片：先按服务端给出（或槽位自动）的角度旋转，再按打印规则
 * 铺满（证件照 / 无边距）或等比留白（其余），并应用当前照片的缩放/平移。
 */
@Composable
private fun PrintSlotPhoto(
    item: Backend.RemoteItem,
    rotate: Int,
    fill: Boolean,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    selected: Boolean,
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
    val borderModifier = if (selected) {
        Modifier.border(2.dp, AccentColor)
    } else {
        Modifier
    }
    when {
        bmp != null -> Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.displayName(),
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
            modifier = modifier
                .then(borderModifier)
                .graphicsLayer {
                    val s = scale.coerceIn(0.5f, 2.5f)
                    // 铺满时平移会露出纸边，按偏移量补一点放大，保证始终盖住槽位。
                    val cover = if (fill) 1f + maxOf(abs(offsetX), abs(offsetY)) else 1f
                    scaleX = s * cover
                    scaleY = s * cover
                    translationX = -offsetX.coerceIn(-1f, 1f) * size.width * 0.5f
                    translationY = -offsetY.coerceIn(-1f, 1f) * size.height * 0.5f
                }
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
