package com.hinnka.mycamera.ui.gallery

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimerry.artrack.Backend
import com.dimerry.artrack.ImageKit
import com.dimerry.artrack.TargetStore
import com.dimerry.artrack.TargetSync
import com.dimerry.artrack.UploadFlow
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 拍摄界面相册里的云端相册页：直接在 GalleryScreen 内展示，不再跳转 Activity。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudAlbumScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backend = remember(context) { Backend(context) }
    val albumDir = remember(context) {
        TargetSync.albumDir(context).also { it.mkdirs() }
    }

    var cloudItems by remember { mutableStateOf<List<Backend.RemoteItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf(false) }
    var showSelectAll by remember { mutableStateOf(false) }

    fun refresh(showLoading: Boolean = true) {
        if (!backend.loggedIn()) {
            loading = false
            refreshing = false
            error = context.getString(R.string.settings_ar_must_login)
            cloudItems = emptyList()
            return
        }
        scope.launch {
            if (showLoading) loading = true else refreshing = true
            val result = withContext(Dispatchers.IO) {
                try {
                    backend.items()
                } catch (t: Throwable) {
                    null
                }
            }
            loading = false
            refreshing = false
            if (result == null) {
                error = context.getString(R.string.settings_ar_cloud_load_failed)
            } else {
                error = null
                cloudItems = result.sortedByDescending { it.createdAt ?: "" }
                selected = selected.filter { id -> cloudItems.any { it.id == id } }.toSet()
            }
        }
    }

    fun syncTargets() {
        if (!backend.loggedIn()) {
            Toast.makeText(
                context,
                R.string.settings_ar_must_login,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (syncing) return
        syncing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val store = TargetStore.get(context)
                    TargetSync.sync(
                        context,
                        backend,
                        store,
                        if (albumDir.exists()) albumDir else null,
                        null
                    )
                } catch (t: Throwable) {
                    null
                }
            }
            syncing = false
            val message = when {
                result == null -> context.getString(R.string.settings_ar_sync_failed)
                result.total == 0 -> context.getString(R.string.settings_ar_sync_empty)
                else -> result.summary()
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            refresh(false)
        }
    }

    fun deleteSelected() {
        val ids = selected.toList()
        if (ids.isEmpty()) return
        scope.launch {
            val errors = withContext(Dispatchers.IO) {
                ids.mapNotNull { id ->
                    try {
                        backend.deleteItem(id)
                    } catch (t: Throwable) {
                        t.message ?: "delete failed"
                    }
                }
            }
            selected = emptySet()
            if (errors.isNotEmpty()) {
                Toast.makeText(context, errors.first(), Toast.LENGTH_LONG).show()
            }
            refresh(false)
        }
    }

    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            UploadFlow.upload(context, backend, uris) {
                refresh(false)
            }
        }
    }

    BackHandler {
        onBack()
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color(0xFF151515),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (selected.isEmpty()) {
                            stringResource(R.string.settings_ar_cloud_album)
                        } else {
                            stringResource(R.string.items_selected, selected.size)
                        },
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.back),
                            tint = Color.White
                        )
                    }
                },
                actions = {
                    if (selected.isEmpty()) {
                        IconButton(
                            enabled = !syncing,
                            onClick = { syncTargets() }
                        ) {
                            Icon(
                                imageVector = AppIcons.Download,
                                contentDescription = stringResource(R.string.settings_ar_sync_targets),
                                tint = if (syncing) {
                                    Color.White.copy(alpha = 0.4f)
                                } else {
                                    Color.White
                                }
                            )
                        }
                        IconButton(
                            enabled = !refreshing,
                            onClick = { refresh() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.refresh),
                                tint = Color.White
                            )
                        }
                        IconButton(
                            enabled = backend.loggedIn(),
                            onClick = {
                                uploadLauncher.launch(
                                    PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageAndVideo
                                    )
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.import_photo),
                                tint = Color.White
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF151515)
                )
            )
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1E1E1E))
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CloudAction(
                        icon = Icons.Default.Delete,
                        label = stringResource(R.string.delete),
                        onClick = { showDelete = true }
                    )
                    CloudAction(
                        icon = AppIcons.SelectAll,
                        label = stringResource(R.string.select_all),
                        onClick = { showSelectAll = true }
                    )
                    CloudAction(
                        icon = Icons.Default.Close,
                        label = stringResource(R.string.cancel),
                        onClick = { selected = emptySet() }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = AccentColor
                    )
                }
                error != null -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = error ?: "",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = { refresh() }) {
                            Text(stringResource(R.string.refresh))
                        }
                    }
                }
                cloudItems.isEmpty() -> {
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
                        items(cloudItems, key = { it.id }) { item ->
                            val isSelected = selected.contains(item.id)
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .clickable {
                                        selected = if (isSelected) {
                                            selected - item.id
                                        } else {
                                            selected + item.id
                                        }
                                    }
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

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.items_selected, selected.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDelete = false
                        deleteSelected()
                    }
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    if (showSelectAll) {
        AlertDialog(
            onDismissRequest = { showSelectAll = false },
            title = { Text(stringResource(R.string.select_all)) },
            text = {
                Text(
                    stringResource(
                        R.string.items_selected,
                        cloudItems.size
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selected = cloudItems.map { it.id }.toSet()
                        showSelectAll = false
                    }
                ) {
                    Text(stringResource(R.string.select_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSelectAll = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }
}

@Composable
private fun CloudAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun CloudThumb(
    item: Backend.RemoteItem,
    backend: Backend,
    albumDir: File,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(item.id, item.imageName) {
        mutableStateOf<Bitmap?>(null)
    }
    var attempted by remember(item.id, item.imageName) {
        mutableStateOf(false)
    }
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
            Text(
                text = "—",
                color = Color.White.copy(alpha = 0.3f),
                fontSize = 18.sp
            )
        }
    } else {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center
        ) {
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
    val full = File(albumDir, "b_${item.id}.jpg")
    if (!full.exists() || full.length() <= 0) {
        if (backend.downloadFresh("/f/$name", full) <= 0) {
            full.delete()
            return null
        }
    }
    val bitmap = ImageKit.decodeSampledOriented(full, 360) ?: return null
    try {
        FileOutputStream(thumb).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }
    } catch (t: Throwable) {
        // 缩略图缓存写失败不影响本次显示
    }
    return bitmap
}
