package com.hinnka.mycamera.ui.gallery

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    onDeleted: () -> Unit = {}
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
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val item = items.getOrNull(pagerState.currentPage)
            CloudDetailAction(
                icon = Icons.Default.Check, // placeholder not used; use text buttons below
                label = stringResource(R.string.delete),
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
            CloudDetailAction(
                icon = Icons.Default.Check,
                label = "打印",
                onClick = {
                    val target = item ?: return@CloudDetailAction
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            try { backend.requestPrint(target.id, "") } catch (t: Throwable) { t.message ?: "error" }
                        }
                        if (err != null) {
                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "已提交打印申请", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            CloudDetailAction(
                icon = Icons.Default.Check,
                label = "保存",
                onClick = {
                    val target = item ?: return@CloudDetailAction
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                val src = ensureCloudImageFile(backend, albumDir, target) ?: return@withContext false
                                val pictures = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES)
                                val outDir = File(pictures, "PhotonCamera")
                                outDir.mkdirs()
                                val out = File(outDir, (target.displayName().ifBlank { target.id }) + ".jpg")
                                src.copyTo(out, overwrite = true)
                                true
                            } catch (_: Throwable) { false }
                        }
                        Toast.makeText(context, if (ok) "已保存到相册" else "保存失败", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }
}

@Composable
private fun CloudDetailAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Text(text = label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
    if (backend.downloadFresh("/f/$name", full) <= 0) {
        full.delete()
        return null
    }
    return full
}
