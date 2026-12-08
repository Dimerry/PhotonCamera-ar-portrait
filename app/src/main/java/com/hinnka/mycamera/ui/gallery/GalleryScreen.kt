package com.hinnka.mycamera.ui.gallery

import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.rememberPreference
import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.utils.PLog
import android.graphics.Rect
import android.graphics.Bitmap
import android.widget.Toast
import java.io.File
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.CheckBox
import android.widget.TextView
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import androidx.compose.ui.graphics.toArgb
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.hinnka.mycamera.R
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.gallery.GalleryRawSource
import com.hinnka.mycamera.gallery.ProcessingPhoto
import com.hinnka.mycamera.ui.components.ProcessingPhotoShimmerView
import coil.load
import coil.dispose
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.utils.OrientationObserver
import com.hinnka.mycamera.viewmodel.GalleryBatchOperation
import com.hinnka.mycamera.viewmodel.GalleryTab
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.DiffUtil
import android.os.Parcelable
import kotlin.math.abs
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ml.AestheticModelManager
import com.hinnka.mycamera.ml.HfModelSource
import com.hinnka.mycamera.ml.HfModelState
import com.hinnka.mycamera.ui.components.HfModelDownloadDialog

/**
 * 相册浏览界面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    onBack: () -> Unit,
    onPhotoClick: (GalleryTab, Int) -> Unit,
    onNavigateToEdit: (String?) -> Unit = {},
    onArAccountClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val photos by viewModel.currentPhotos.collectAsState()
    val processingPhotos by viewModel.processingPhotos.collectAsState()
    var previousProcessingIds by remember { mutableStateOf(processingPhotos.keys.toSet()) }
    LaunchedEffect(processingPhotos.keys) {
        (previousProcessingIds - processingPhotos.keys).forEach(viewModel::invalidatePreviewCache)
        previousProcessingIds = processingPhotos.keys.toSet()
        viewModel.selectedPhotos.filter { it.id in processingPhotos }.forEach(viewModel::togglePhotoSelection)
    }
    val context = LocalContext.current
    val isLoading by viewModel.isLoading.collectAsState()
    val isSystemLoadingMore by viewModel.isSystemLoadingMore.collectAsState()
    val isPhotonLoadingMore by viewModel.isPhotonLoadingMore.collectAsState()
    val isSharing by viewModel.isSharing.collectAsState()
    val isExporting by viewModel.isExporting.collectAsState()
    val isPastingSettings by viewModel.isPastingSettings.collectAsState()
    val hasCopiedEditSettings by viewModel.hasCopiedEditSettings.collectAsState()
    val batchOperationProgress by viewModel.batchOperationProgress.collectAsState()
    val isSelectionMode = viewModel.isSelectionMode
    val selectedPhotos = viewModel.selectedPhotos
    val selectedImageCount = selectedPhotos.count { it.isImage }
    val selectedTab = viewModel.selectedTab
    val hasPermission = viewModel.hasGalleryPermission
    val isBatchOperationRunning = isExporting || isPastingSettings
    val scope = rememberCoroutineScope()
    var shouldRenderGrid by rememberSaveable { mutableStateOf(false) }

    var showAestheticScores by rememberPreference(UserPreferences::showAestheticScores)
    val aestheticModelState by remember(context.applicationContext) {
        AestheticModelManager.observe(context)
    }.collectAsState()
    // Scores were switched on while the model is missing; they are shown once it is installed.
    var pendingShowAestheticScores by remember { mutableStateOf(false) }
    LaunchedEffect(aestheticModelState, pendingShowAestheticScores) {
        if (aestheticModelState is HfModelState.Ready && pendingShowAestheticScores) {
            pendingShowAestheticScores = false
            showAestheticScores = true
        }
    }
    val aestheticScores by viewModel.aestheticScores.collectAsState()
    val isAestheticScoreVisible = showAestheticScores && aestheticModelState is HfModelState.Ready

    BackHandler(enabled = isSelectionMode) {
        if (!isBatchOperationRunning) {
            viewModel.exitSelectionMode()
        }
    }

    fun importSelectedMedia(selection: SelectedVisualMedia) {
        val uris = selection.uris
        if (uris.isEmpty()) return
        val uniqueUris = uris.distinct().also { distinct ->
            if (distinct.size != uris.size) {
                PLog.d("GalleryScreen", "Ignoring ${uris.size - distinct.size} duplicate selected media URI(s)")
            }
        }
        val videoUris = uniqueUris.map { selection.pairedVideoUris[it] }
        viewModel.importPhotos(uniqueUris, videoUris) { importedIds ->
            val failedCount = uniqueUris.size - importedIds.size
            if (failedCount > 0) {
                Toast.makeText(context, context.getString(R.string.import_failed, failedCount), Toast.LENGTH_SHORT).show()
            }
            if (importedIds.size == 1) {
                val newPhotoId = importedIds.first()
                viewModel.setCurrentPhotoById(newPhotoId)
                viewModel.enterEditMode()
                onNavigateToEdit(newPhotoId)
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = PickMultipleVisualMediaWithLivePhoto()
    ) { selection ->
        PLog.d(
            "GalleryScreen",
            "Received photo picker result: ${selection.uris.size} media URI(s), ${selection.pairedVideoUris.size} Live Photo pair(s)"
        )
        importSelectedMedia(selection)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importSelectedMedia(SelectedVisualMedia(uris))
    }
    var showImportSources by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            viewModel.checkGalleryPermission()
        }
    }

    // Activity Result Launcher for batch delete confirmation
    val batchDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK || viewModel.selectedTab == GalleryTab.PHOTON) {
            // User confirmed deletion or we are in PHOTON tab (delete internal photos anyway)
            viewModel.deleteBatchPhotosAfterConfirmation()
        } else {
            // User cancelled deletion in SYSTEM tab
            viewModel.clearBatchDeleteRequest()
        }
    }

    // Monitor batchDeletePendingIntent and launch system delete dialog
    LaunchedEffect(viewModel.batchDeletePendingIntent) {
        viewModel.batchDeletePendingIntent?.let { pendingIntent ->
            try {
                batchDeleteLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } catch (e: Exception) {
                // Failed to launch, clear the request
                viewModel.clearBatchDeleteRequest()
            }
        }
    }

    var showDeleteDialog by remember { mutableStateOf(false) }

    // 首次进入时先让导航过渡完成，再挂载重型网格，避免首屏动画和列表构建抢主线程。
    LaunchedEffect(Unit) {
        viewModel.loadCurrentTabData()
        delay(300L)
        shouldRenderGrid = true
    }

    fun loadCurrentTabData() {
        scope.launch {
            viewModel.loadCurrentTabData()
        }
    }

    // 监听生命周期，onResume 时刷新列表
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                loadCurrentTabData()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }



    val cloudBackend = remember(context) { com.dimerry.artrack.Backend(context) }
    val cloudAlbumDir = remember(context) {
        com.dimerry.artrack.TargetSync.albumDir(context).also { it.mkdirs() }
    }
    var cloudItems by remember { mutableStateOf<List<com.dimerry.artrack.Backend.RemoteItem>>(emptyList()) }
    var cloudLoggedIn by remember { mutableStateOf(cloudBackend.loggedIn()) }
    var cloudLoading by remember { mutableStateOf(false) }
    var cloudRefreshing by remember { mutableStateOf(false) }
    var cloudSyncing by remember { mutableStateOf(false) }
    var cloudError by remember { mutableStateOf<String?>(null) }
    var cloudSelected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var cloudDetailIndex by remember { mutableStateOf<Int?>(null) }
    var showCloudDeleteDialog by remember { mutableStateOf(false) }
    var cloudPrintMode by remember { mutableStateOf<String?>(null) }
    // 云相册排序：拍摄时间/添加时间，默认拍摄时间新的在上。
    var cloudSortTaken by rememberSaveable { mutableStateOf(true) }
    var cloudSortDesc by rememberSaveable { mutableStateOf(true) }
    val isCloudSelectionMode = selectedTab == GalleryTab.AR && cloudSelected.isNotEmpty()

    fun sortCloud(
        list: List<com.dimerry.artrack.Backend.RemoteItem>,
        taken: Boolean = cloudSortTaken,
        desc: Boolean = cloudSortDesc,
    ): List<com.dimerry.artrack.Backend.RemoteItem> {
        val cmp = compareBy<com.dimerry.artrack.Backend.RemoteItem> {
            val key = if (taken) {
                it.takenAt?.takeIf { v -> v.isNotEmpty() } ?: it.createdAt
            } else {
                it.createdAt
            }
            key ?: ""
        }.thenBy { it.createdAt ?: "" }
        return if (desc) list.sortedWith(cmp.reversed()) else list.sortedWith(cmp)
    }

    fun setCloudSort(taken: Boolean, desc: Boolean) {
        cloudSortTaken = taken
        cloudSortDesc = desc
        cloudItems = sortCloud(cloudItems, taken, desc)
    }

    fun refreshCloud(showLoading: Boolean = true) {
        cloudLoggedIn = cloudBackend.loggedIn()
        if (!cloudLoggedIn) {
            cloudLoading = false
            cloudRefreshing = false
            cloudError = context.getString(R.string.settings_ar_must_login)
            cloudItems = emptyList()
            return
        }
        scope.launch {
            if (showLoading) cloudLoading = true else cloudRefreshing = true
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    cloudBackend.items()
                } catch (_: Throwable) {
                    null
                }
            }
            cloudLoading = false
            cloudRefreshing = false
            if (result == null) {
                cloudError = context.getString(R.string.settings_ar_cloud_load_failed)
            } else {
                cloudError = null
                cloudItems = sortCloud(result)
                cloudSelected = cloudSelected.filter { id -> cloudItems.any { it.id == id } }.toSet()
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val signedIn = cloudBackend.loggedIn()
        if (signedIn != cloudLoggedIn) {
            cloudLoggedIn = signedIn
            if (selectedTab == GalleryTab.AR) refreshCloud(false)
        }
    }

    fun syncCloudTargets() {
        if (!cloudBackend.loggedIn()) {
            Toast.makeText(context, R.string.settings_ar_must_login, Toast.LENGTH_SHORT).show()
            return
        }
        if (cloudSyncing) return
        cloudSyncing = true
        scope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    val store = com.dimerry.artrack.TargetStore.get(context)
                    com.dimerry.artrack.TargetSync.sync(
                        context,
                        cloudBackend,
                        store,
                        if (cloudAlbumDir.exists()) cloudAlbumDir else null,
                        null
                    )
                } catch (_: Throwable) {
                    null
                }
            }
            cloudSyncing = false
            val message = when {
                result == null -> context.getString(R.string.settings_ar_sync_failed)
                result.busy -> context.getString(R.string.settings_ar_sync_running)
                result.total == 0 -> context.getString(R.string.settings_ar_sync_empty)
                else -> result.summary()
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            refreshCloud(false)
        }
    }

    fun deleteSelectedCloud() {
        val ids = cloudSelected.toList()
        if (ids.isEmpty()) return
        scope.launch {
            val errors = kotlinx.coroutines.withContext(Dispatchers.IO) {
                ids.mapNotNull { id ->
                    try {
                        cloudBackend.deleteItem(id)
                    } catch (t: Throwable) {
                        t.message ?: "delete failed"
                    }
                }
            }
            cloudSelected = emptySet()
            if (errors.isNotEmpty()) {
                Toast.makeText(context, errors.first(), Toast.LENGTH_LONG).show()
            }
            refreshCloud(false)
        }
    }

    fun printSelectedCloud() {
        val ids = cloudSelected.toList()
        if (ids.isEmpty()) return
        scope.launch {
            var ok = 0
            var firstErr: String? = null
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                ids.forEach { id ->
                    val err = try { cloudBackend.requestPrint(id, "") } catch (t: Throwable) { t.message ?: "error" }
                    if (err == null) ok++ else if (firstErr == null) firstErr = err
                }
            }
            val fail = ids.size - ok
            Toast.makeText(
                context,
                if (fail == 0) "已提交 ${ok} 张打印申请" else "已提交 ${ok} 张，失败 ${fail}${firstErr?.let { "（$it）" } ?: ""}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    var cloudVideoTarget by remember { mutableStateOf<com.dimerry.artrack.Backend.RemoteItem?>(null) }
    val cloudVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        val target = cloudVideoTarget
        cloudVideoTarget = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            Toast.makeText(context, "正在上传视频…", Toast.LENGTH_SHORT).show()
            val err = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val display = com.dimerry.artrack.UploadKit.displayName(context, uri)
                val src = com.dimerry.artrack.UploadKit.copyToCache(context, uri, display)
                    ?: return@withContext "读取视频失败"
                val mime = com.dimerry.artrack.UploadKit.mimeOf(display)?.takeIf { it.startsWith("video/") } ?: "video/mp4"
                val result = try { cloudBackend.attachVideo(target.id, src, mime) } catch (t: Throwable) { t.message ?: "上传失败" }
                src.delete()
                result
            }
            if (err != null) {
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, "视频已上传，服务端转码中", Toast.LENGTH_SHORT).show()
                refreshCloud(false)
            }
        }
    }

    fun playCloudVideo(item: com.dimerry.artrack.Backend.RemoteItem) {
        if (!item.videoReady()) {
            Toast.makeText(context, "视频转码中或未上传", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, "正在准备视频…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val file = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val dir = com.dimerry.artrack.TargetSync.albumDir(context).apply { mkdirs() }
                val v = File(dir, "v_${item.id}.mp4")
                val mark = File(dir, "v_${item.id}.server")
                val markName = if (mark.exists()) mark.readText().trim() else ""
                if (v.exists() && v.length() > 0 && item.videoName == markName) return@withContext v
                v.delete(); mark.delete()
                val name = item.videoName ?: return@withContext null
                val path = if (name.startsWith("/")) name else "/f/$name"
                val n = cloudBackend.download(path, v, null)
                if (n > 0) {
                    mark.writeText(item.videoName ?: "")
                    v
                } else {
                    v.delete()
                    null
                }
            }
            if (file == null) {
                Toast.makeText(context, "视频下载失败（服务端可能还在转码）", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val player = android.content.Intent(context, com.dimerry.artrack.VideoPlayerActivity::class.java)
            player.putExtra(com.dimerry.artrack.VideoPlayerActivity.EXTRA_PATH, file.absolutePath)
            try {
                context.startActivity(player)
            } catch (_: Throwable) {
                try {
                    com.dimerry.artrack.VideoPlayerOverlay.show(context as android.app.Activity, file)
                } catch (t: Throwable) {
                    Toast.makeText(context, "视频播放器打开失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val cloudUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris: List<android.net.Uri> ->
        if (uris.isNotEmpty()) {
            com.dimerry.artrack.UploadFlow.upload(context, cloudBackend, uris) {
                refreshCloud(false)
            }
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == GalleryTab.AR) {
            cloudLoggedIn = cloudBackend.loggedIn()
            refreshCloud(cloudItems.isEmpty())
        } else {
            cloudSelected = emptySet()
            cloudDetailIndex = null
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    modifier = Modifier,
                    title = {
                        val selectionCount = when {
                            isCloudSelectionMode -> cloudSelected.size
                            isSelectionMode -> selectedPhotos.size
                            else -> 0
                        }
                        if (selectionCount > 0) {
                            Text(
                                text = stringResource(R.string.items_selected, selectionCount),
                                color = Color.White
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.gallery),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                when {
                                    isCloudSelectionMode -> cloudSelected = emptySet()
                                    isSelectionMode -> viewModel.exitSelectionMode()
                                    else -> onBack()
                                }
                            },
                            enabled = !isBatchOperationRunning
                        ) {
                            Icon(
                                imageVector = if (isCloudSelectionMode || isSelectionMode) {
                                    Icons.Default.Close
                                } else {
                                    Icons.AutoMirrored.Filled.ArrowBack
                                },
                                contentDescription = stringResource(R.string.back),
                                tint = if (isBatchOperationRunning) {
                                    Color.White.copy(alpha = 0.38f)
                                } else {
                                    Color.White
                                }
                            )
                        }
                    },
                    actions = {
                        androidx.compose.animation.AnimatedContent(
                            targetState = Triple(selectedTab, isSelectionMode, isCloudSelectionMode),
                            transitionSpec = {
                                androidx.compose.animation.fadeIn() togetherWith androidx.compose.animation.fadeOut()
                            },
                            label = "galleryTopActions"
                        ) { (tab, systemSelection, cloudSelection) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                when {
                                    systemSelection -> {
                                        IconButton(
                                            onClick = {
                                                val selectable = photos.filterNot { it.id in processingPhotos }
                                                val allSelected = selectable.all { photo -> selectedPhotos.any { it.id == photo.id } }
                                                if (allSelected) {
                                                    selectedPhotos.toList().forEach(viewModel::togglePhotoSelection)
                                                } else {
                                                    selectable.filter { photo -> selectedPhotos.none { it.id == photo.id } }
                                                        .forEach(viewModel::togglePhotoSelection)
                                                }
                                            },
                                            enabled = !isBatchOperationRunning
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.SelectAll,
                                                contentDescription = stringResource(R.string.select_all),
                                                tint = if (isBatchOperationRunning) {
                                                    Color.White.copy(alpha = 0.38f)
                                                } else {
                                                    Color.White
                                                }
                                            )
                                        }
                                    }

                                    cloudSelection -> {
                                        IconButton(
                                            onClick = {
                                                cloudSelected = if (cloudSelected.size == cloudItems.size) {
                                                    emptySet()
                                                } else {
                                                    cloudItems.map { it.id }.toSet()
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.SelectAll,
                                                contentDescription = stringResource(R.string.select_all),
                                                tint = Color.White
                                            )
                                        }
                                        IconButton(onClick = { cloudPrintMode = "photo" }, enabled = cloudSelected.size == 1) {
                                            Icon(imageVector = AppIcons.Print, contentDescription = "打印", tint = Color.White)
                                        }
                                        IconButton(onClick = { cloudPrintMode = "idphoto" }, enabled = cloudSelected.isNotEmpty()) {
                                            Icon(imageVector = AppIcons.IdPhoto, contentDescription = "证件照打印", tint = Color.White)
                                        }
                                        IconButton(onClick = { cloudPrintMode = "sheet" }, enabled = cloudSelected.size >= 2) {
                                            Icon(imageVector = AppIcons.Collage, contentDescription = "拼版打印", tint = Color.White)
                                        }
                                        CloudSortControl(
                                            taken = cloudSortTaken,
                                            desc = cloudSortDesc,
                                            onChanged = { taken, desc -> setCloudSort(taken, desc) },
                                        )
                                        IconButton(onClick = { showCloudDeleteDialog = true }) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = stringResource(R.string.delete),
                                                tint = Color.White
                                            )
                                        }
                                    }

                                    tab == GalleryTab.AR -> {
                                        CloudSortControl(
                                            taken = cloudSortTaken,
                                            desc = cloudSortDesc,
                                            onChanged = { taken, desc -> setCloudSort(taken, desc) },
                                        )
                                        IconButton(onClick = {
                                            context.startActivity(
                                                android.content.Intent(context, com.dimerry.artrack.TrashActivity::class.java)
                                            )
                                        }) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "回收站",
                                                tint = Color.White
                                            )
                                        }
                                        IconButton(
                                            enabled = !cloudSyncing,
                                            onClick = { syncCloudTargets() }
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.Download,
                                                contentDescription = stringResource(R.string.settings_ar_sync_targets),
                                                tint = if (cloudSyncing) {
                                                    Color.White.copy(alpha = 0.4f)
                                                } else {
                                                    Color.White
                                                }
                                            )
                                        }
                                        if (!cloudLoggedIn) {
                                            IconButton(onClick = onArAccountClick) {
                                                Icon(
                                                    imageVector = Icons.Default.AccountCircle,
                                                    contentDescription = stringResource(R.string.settings_ar_login_title),
                                                    tint = Color.White
                                                )
                                            }
                                        }
                                        IconButton(
                                            enabled = cloudLoggedIn,
                                            onClick = {
                                                cloudUploadLauncher.launch(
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

                                    else -> {
                                        IconButton(onClick = {
                                            when {
                                                showAestheticScores -> showAestheticScores = false
                                                AestheticModelManager.isInstalled(context) -> showAestheticScores = true
                                                else -> pendingShowAestheticScores = true
                                            }
                                        }) {
                                            Icon(
                                                imageVector = AppIcons.AutoAwesome,
                                                contentDescription = stringResource(R.string.gallery_aesthetic_score),
                                                tint = if (isAestheticScoreVisible) AccentColor else Color.White
                                            )
                                        }
                                        Box {
                                            IconButton(onClick = { showImportSources = true }) {
                                                Icon(
                                                    imageVector = AppIcons.AddPhotoAlternate,
                                                    contentDescription = stringResource(R.string.import_photo),
                                                    tint = Color.White
                                                )
                                            }
                                            DropdownMenu(expanded = showImportSources, onDismissRequest = { showImportSources = false }) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.import_from_photo_library)) },
                                                    onClick = {
                                                        showImportSources = false
                                                        photoPickerLauncher.launch(
                                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                                        )
                                                    }
                                                )
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.import_from_files)) },
                                                    onClick = {
                                                        showImportSources = false
                                                        filePickerLauncher.launch(
                                                            arrayOf("image/*", "video/*", "application/octet-stream")
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color(0xFF151515)
                    )
                )
                if (!isSelectionMode) {
                    GalleryTabRow(
                        selectedTab = selectedTab,
                        onTabSelected = { tab ->
                            scope.launch {
                                viewModel.selectTab(tab)
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            // 多选模式下显示操作栏
            AnimatedVisibility(
                visible = isSelectionMode && selectedPhotos.isNotEmpty(),
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                Surface(
                    color = Color(0xFF1A1A1A),
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        batchOperationProgress?.let { progress ->
                            val progressLabel = when (progress.operation) {
                                GalleryBatchOperation.PASTE_SETTINGS ->
                                    R.string.pasting_settings_progress
                                GalleryBatchOperation.EXPORT ->
                                    R.string.exporting_progress
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        progressLabel,
                                        progress.completed,
                                        progress.total
                                    ),
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 12.sp
                                )
                                LinearProgressIndicator(
                                    progress = {
                                        progress.completed.toFloat() /
                                            progress.total.coerceAtLeast(1).toFloat()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp),
                                    color = AccentColor,
                                    trackColor = Color.White.copy(alpha = 0.15f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            // 删除按钮
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable(
                                    enabled = !isBatchOperationRunning
                                ) {
                                    showDeleteDialog = true
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.delete),
                                    tint = if (isBatchOperationRunning) {
                                        Color.White.copy(alpha = 0.38f)
                                    } else {
                                        Color.White
                                    },
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.delete),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            // 分享按钮
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable(
                                    enabled = !isSharing && !isBatchOperationRunning
                                ) {
                                    viewModel.shareSelectedPhotos()
                                }
                            ) {
                                if (isSharing) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(28.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = stringResource(R.string.share),
                                        tint = if (isBatchOperationRunning) {
                                            Color.White.copy(alpha = 0.38f)
                                        } else {
                                            Color.White
                                        },
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.share),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            // 批量粘贴设置
                            val canPasteSettings = hasCopiedEditSettings &&
                                selectedImageCount > 0 &&
                                !isBatchOperationRunning
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable(enabled = canPasteSettings) {
                                    viewModel.pasteCopiedSettingsToSelectedPhotos {
                                            successCount,
                                            total ->
                                            Toast.makeText(
                                                context,
                                                context.getString(
                                                    R.string.paste_settings_complete,
                                                    successCount,
                                                    total
                                                ),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = AppIcons.ContentCopy,
                                    contentDescription =
                                        stringResource(R.string.paste_settings),
                                    tint = if (canPasteSettings) {
                                        AccentColor
                                    } else {
                                        Color.White.copy(alpha = 0.38f)
                                    },
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.paste_settings),
                                    color = if (canPasteSettings) {
                                        Color.White
                                    } else {
                                        Color.White.copy(alpha = 0.38f)
                                    },
                                    fontSize = 12.sp
                                )
                            }

                            // 批量导出
                            if (viewModel.selectedTab == GalleryTab.PHOTON) {
                                val canExport = selectedImageCount > 0 &&
                                    !isBatchOperationRunning
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable(enabled = canExport) {
                                        viewModel.exportSelectedPhotos { count ->
                                            if (count > 0) {
                                                Toast.makeText(
                                                    context,
                                                    R.string.export_complete,
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Output,
                                        contentDescription =
                                            stringResource(R.string.export),
                                        tint = if (canExport) {
                                            AccentColor
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.export),
                                        color = if (canExport) {
                                            Color.White
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        containerColor = Color(0xFF151515),
        modifier = modifier
    ) { paddingValues ->
        if (selectedTab == GalleryTab.AR) {
            CloudAlbumTabContent(
                items = cloudItems,
                loading = cloudLoading,
                error = cloudError,
                selectedIds = cloudSelected,
                albumDir = cloudAlbumDir,
                backend = cloudBackend,
                onRefresh = { refreshCloud() },
                onItemClick = { index ->
                    if (cloudSelected.isNotEmpty()) {
                        val id = cloudItems.getOrNull(index)?.id ?: return@CloudAlbumTabContent
                        cloudSelected = if (cloudSelected.contains(id)) cloudSelected - id else cloudSelected + id
                    } else {
                        cloudDetailIndex = index
                    }
                },
                onItemLongClick = { index ->
                    val id = cloudItems.getOrNull(index)?.id ?: return@CloudAlbumTabContent
                    cloudSelected = if (cloudSelected.contains(id)) cloudSelected - id else cloudSelected + id
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            )
        } else PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = {
                loadCurrentTabData()
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (selectedTab == GalleryTab.SYSTEM && !hasPermission) {
                // 权限缺失提示
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.permission_required_gallery),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = {
                            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(
                                    android.Manifest.permission.READ_MEDIA_IMAGES,
                                    android.Manifest.permission.READ_MEDIA_VIDEO
                                )
                            } else {
                                arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                            permissionLauncher.launch(permission)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentColor)
                    ) {
                        Text(stringResource(R.string.grant_permission))
                    }
                }
            } else if (photos.isEmpty()) {
                // 空状态
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.no_photos),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center
                    )
                }
            } else if (!shouldRenderGrid) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = AccentColor,
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.dp
                    )
                }
            } else {
                val currentPhotos = photos
                val gridEntries = remember(currentPhotos, context) {
                    buildGalleryGridEntries(
                        context = context,
                        photos = currentPhotos
                    )
                }
                GalleryRecyclerGrid(
                    entries = gridEntries,
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    selectedPhotos = selectedPhotos,
                    processingPhotos = processingPhotos,
                    isSelectionMode = isSelectionMode,
                    isSelectionEnabled = !isBatchOperationRunning,
                    aestheticScores = if (isAestheticScoreVisible) aestheticScores else null,
                    isLoadingMore = (selectedTab == GalleryTab.SYSTEM && isSystemLoadingMore) ||
                            (selectedTab == GalleryTab.PHOTON && isPhotonLoadingMore),
                    onPhotoClick = onPhotoClick,
                    onLoadMore = { scope.launch { viewModel.loadCurrentTabMore() } },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    var deleteExportedPref by rememberPreference(UserPreferences::deleteExported)

    if (pendingShowAestheticScores) {
        var aestheticModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        HfModelDownloadDialog(
            title = stringResource(R.string.aesthetic_model_title),
            description = stringResource(R.string.aesthetic_model_description),
            state = aestheticModelState,
            source = aestheticModelSource,
            onSourceChange = { aestheticModelSource = it },
            onDownload = { AestheticModelManager.download(context, aestheticModelSource) },
            onDismiss = { pendingShowAestheticScores = false }
        )
    }

    val printMode = cloudPrintMode
    if (printMode != null && selectedTab == GalleryTab.AR) {
        val selectedCloudItems = cloudItems.filter { cloudSelected.contains(it.id) }
        if (selectedCloudItems.isNotEmpty()) {
            CloudPrintPreviewDialog(
                mode = printMode,
                items = selectedCloudItems,
                backend = cloudBackend,
                albumDir = cloudAlbumDir,
                onDismiss = { cloudPrintMode = null },
                onSubmitted = {
                    cloudPrintMode = null
                    cloudSelected = emptySet()
                }
            )
        } else {
            cloudPrintMode = null
        }
    }

    if (showCloudDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showCloudDeleteDialog = false },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.delete_multiple_confirm, cloudSelected.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCloudDeleteDialog = false
                        deleteSelectedCloud()
                    }
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloudDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }

    val detailIndex = cloudDetailIndex
    if (detailIndex != null && selectedTab == GalleryTab.AR) {
        CloudPhotoDetailScreen(
            items = cloudItems,
            initialIndex = detailIndex,
            backend = cloudBackend,
            albumDir = cloudAlbumDir,
            onDismiss = { cloudDetailIndex = null },
            onDeleted = { refreshCloud() },
            onChanged = { refreshCloud(false) },
            onPrint = { item ->
                cloudSelected = setOf(item.id)
                cloudPrintMode = "photo"
            },
            onPlayVideo = { item -> playCloudVideo(item) },
            onChangeVideo = { item ->
                cloudVideoTarget = item
                cloudVideoLauncher.launch("video/*")
            }
        )
    }

    // 删除确认对话框
    if (showDeleteDialog) {
        val exportedPhotosCount = remember(selectedPhotos) {
            selectedPhotos.sumOf { photo ->
                val baseCount = photo.metadata?.exportedUris?.size ?: 0
                val sourceUri = photo.metadata?.sourceUri
                val isVideoAndCaptured = photo.isVideo &&
                        photo.metadata?.isImported != true &&
                        !sourceUri.isNullOrBlank()
                baseCount + (if (isVideoAndCaptured) 1 else 0)
            }
        }
        val selectedOnlyVideos = remember(selectedPhotos) {
            selectedPhotos.isNotEmpty() && selectedPhotos.all { it.isVideo }
        }
        var deleteExportedState by remember(showDeleteDialog) { mutableStateOf(deleteExportedPref) }

        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.delete_multiple_confirm, selectedPhotos.size)
                    )
                    if (viewModel.selectedTab == GalleryTab.PHOTON) {
                        if (exportedPhotosCount > 0) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { deleteExportedState = !deleteExportedState }
                                    .padding(vertical = 4.dp)
                            ) {
                                Checkbox(
                                    checked = deleteExportedState,
                                    onCheckedChange = { deleteExportedState = it },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = AccentColor,
                    checkmarkColor = OnAccentColor,
                                        uncheckedColor = Color.White.copy(alpha = 0.6f)
                                    )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (selectedOnlyVideos) {
                                        stringResource(R.string.delete_exported_videos_count, exportedPhotosCount)
                                    } else {
                                        stringResource(R.string.delete_exported_photos_count, exportedPhotosCount)
                                    },
                                    color = Color.White,
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val finalDeleteExported = if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) deleteExportedState else true
                        if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) {
                            deleteExportedPref = deleteExportedState
                        }
                        viewModel.deleteSelectedPhotos(finalDeleteExported)
                        showDeleteDialog = false
                    }
                ) {
                    Text(stringResource(R.string.delete), color = Color.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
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
private fun GalleryTabRow(
    selectedTab: GalleryTab,
    onTabSelected: (GalleryTab) -> Unit
) {
    // 拍摄页相册：系统相册在左，AR 云相册在右。
    // AR 云相册在 GalleryScreen 内直接展示。
    val tabs = listOf(GalleryTab.SYSTEM, GalleryTab.AR)
    val selectedTabIndex = tabs.indexOf(selectedTab).takeIf { it >= 0 } ?: 0
    TabRow(
        selectedTabIndex = selectedTabIndex,
        containerColor = Color(0xFF151515),
        contentColor = Color.White,
        indicator = { tabPositions ->
            TabRowDefaults.SecondaryIndicator(
                modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                color = AccentColor
            )
        }
    ) {
        Tab(
            selected = selectedTab == GalleryTab.SYSTEM,
            onClick = { onTabSelected(GalleryTab.SYSTEM) },
            text = { Text(stringResource(R.string.gallery_system)) }
        )
        Tab(
            selected = selectedTab == GalleryTab.AR,
            onClick = { onTabSelected(GalleryTab.AR) },
            text = { Text(stringResource(R.string.gallery_ar_cloud)) }
        )
    }
}

@Composable
private fun GalleryRecyclerGrid(
    entries: List<GalleryGridEntry>,
    selectedTab: GalleryTab,
    viewModel: GalleryViewModel,
    selectedPhotos: List<MediaData>,
    processingPhotos: Map<String, ProcessingPhoto>,
    isSelectionMode: Boolean,
    isSelectionEnabled: Boolean,
    aestheticScores: Map<String, Float>?,
    isLoadingMore: Boolean,
    onPhotoClick: (GalleryTab, Int) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedPhotoIds = selectedPhotos.map { it.id }.toSet()
    val adapter = remember {
        GalleryRecyclerAdapter()
    }

    // Preserve scroll state for each tab separately
    var photonScrollState by rememberSaveable { mutableStateOf<Parcelable?>(null) }
    var systemScrollState by rememberSaveable { mutableStateOf<Parcelable?>(null) }

    val currentScrollState = if (selectedTab == GalleryTab.PHOTON) photonScrollState else systemScrollState

    key(selectedTab) {
        val currentTab = selectedTab
        val rvHolder = remember { arrayOfNulls<RecyclerView>(1) }
        DisposableEffect(Unit) {
            onDispose {
                val state = rvHolder[0]?.layoutManager?.onSaveInstanceState()
                if (currentTab == GalleryTab.PHOTON) {
                    photonScrollState = state
                } else {
                    systemScrollState = state
                }
            }
        }

        AndroidView(
            modifier = modifier,
            factory = { context ->
                val container = FrameLayout(context)
                val spacingPx = (4f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                val recyclerView = RecyclerView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    layoutManager = StaggeredGridLayoutManager(3, RecyclerView.VERTICAL).apply {
                        gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
                        // Restore state for this specific tab
                        currentScrollState?.let { onRestoreInstanceState(it) }
                    }
                    setPadding(spacingPx / 2, spacingPx / 2, spacingPx / 2, spacingPx / 2)
                    clipToPadding = false
                    overScrollMode = RecyclerView.OVER_SCROLL_NEVER
                    isVerticalScrollBarEnabled = false
                    itemAnimator = null
                    setHasFixedSize(false)
                    addItemDecoration(GalleryGridSpacingDecoration(spacingPx))
                    this.adapter = adapter
                    rvHolder[0] = this

                    // Save state when scrolling stops
                    addOnScrollListener(object : RecyclerView.OnScrollListener() {
                        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                                val state = layoutManager?.onSaveInstanceState()
                                if (selectedTab == GalleryTab.PHOTON) {
                                    photonScrollState = state
                                } else {
                                    systemScrollState = state
                                }
                            }
                        }
                    })
                }
                container.addView(recyclerView)

                val fastScroller = GalleryFastScrollerView(context, recyclerView).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                container.addView(fastScroller)

                container
            },
            update = { container ->
                val recyclerView = container.getChildAt(0) as RecyclerView
                val fastScroller = container.getChildAt(1) as GalleryFastScrollerView
                val spanCount = 3 // Keep 3 columns as requested
                val layoutManager = recyclerView.layoutManager as? StaggeredGridLayoutManager
                if (layoutManager != null && layoutManager.spanCount != spanCount) {
                    layoutManager.spanCount = spanCount
                }

                fastScroller.onScrollEnd = {
                    val state = recyclerView.layoutManager?.onSaveInstanceState()
                    if (selectedTab == GalleryTab.PHOTON) {
                        photonScrollState = state
                    } else {
                        systemScrollState = state
                    }
                }

                adapter.bindState(
                    entries = entries,
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    selectedPhotoIds = selectedPhotoIds,
                    processingPhotos = processingPhotos,
                    isSelectionMode = isSelectionMode,
                    isSelectionEnabled = isSelectionEnabled,
                    aestheticScores = aestheticScores,
                    isLoadingMore = isLoadingMore,
                    isLandscape = OrientationObserver.isUiLandscape,
                    rotationDegrees = OrientationObserver.uiRotationDegrees,
                    onPhotoClick = { tab, index ->
                        val state = recyclerView.layoutManager?.onSaveInstanceState()
                        if (tab == GalleryTab.PHOTON) {
                            photonScrollState = state
                        } else {
                            systemScrollState = state
                        }
                        onPhotoClick(tab, index)
                    },
                    onLoadMore = onLoadMore
                )
                if (recyclerView.adapter == null) {
                    recyclerView.adapter = adapter
                }
                // Ensure layout is recalculated if entries changed to prevent gaps
                (recyclerView.layoutManager as? StaggeredGridLayoutManager)?.invalidateSpanAssignments()

                fastScroller.setEntries(entries)

                // 详情页传回照片 ID；日期标题和全宽照片使网格位置不同于照片索引。
                val scrollTarget = viewModel.galleryScrollTarget
                if (layoutManager != null && scrollTarget?.tab == selectedTab) {
                    val targetPosition = entries.indexOfFirst {
                        it is GalleryGridEntry.Photo && it.photo.id == scrollTarget.photoId
                    }
                    if (targetPosition >= 0) {
                        layoutManager.scrollToPositionWithOffset(targetPosition, 0)
                        PLog.d("GalleryScreen", "Located ${scrollTarget.photoId} at grid position $targetPosition")
                        viewModel.consumeGalleryScrollTarget(scrollTarget)
                    }
                }
            }
        )
    }
}

private class GalleryFastScrollerView(
    context: Context,
    private val recyclerView: RecyclerView
) : View(context) {
    var onScrollEnd: (() -> Unit)? = null
    private val density = context.resources.displayMetrics.density
    private val thumbWidth = (4 * density).toInt()
    private val thumbHeight = (56 * density).toInt()
    private val trackWidth = (6 * density).toInt()
    private val touchAreaWidth = (24 * density).toInt()
    private val bubbleMargin = (48 * density).toInt()

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FF5722.toInt() // Selection overlay annotation
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x29FFFFFF.toInt() // White with 0.16 alpha
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        textSize = 13 * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private var entries: List<GalleryGridEntry> = emptyList()
    private var isDragging = false
    private var lastTouchY = 0f
    private var thumbAlpha = 0f
    private var dragLabel: String? = null

    private val hideRunnable = Runnable {
        animateThumb(0f)
    }

    init {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!isDragging) {
                    showThumb()
                    invalidate()
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE && !isDragging) {
                    postDelayed(hideRunnable, 900)
                } else {
                    removeCallbacks(hideRunnable)
                    showThumb()
                }
            }
        })
    }

    fun setEntries(entries: List<GalleryGridEntry>) {
        this.entries = entries
        invalidate()
    }

    private fun showThumb() {
        removeCallbacks(hideRunnable)
        if (thumbAlpha < 1f) {
            animateThumb(1f)
        }
    }

    private fun animateThumb(targetAlpha: Float) {
        animate().alpha(targetAlpha).setDuration(180).start()
        thumbAlpha = targetAlpha
    }

    override fun onDraw(canvas: Canvas) {
        if (entries.isEmpty() || thumbAlpha == 0f && !isDragging) return

        val range = recyclerView.computeVerticalScrollRange()
        val extent = recyclerView.computeVerticalScrollExtent()
        val offset = recyclerView.computeVerticalScrollOffset()

        if (range <= extent) return

        val usableHeight = height - thumbHeight
        val progress = offset.toFloat() / (range - extent).toFloat()
        val thumbTop = (progress * usableHeight).coerceIn(0f, usableHeight.toFloat())

        // Draw track
        val trackLeft = width - trackWidth.toFloat()
        canvas.drawRoundRect(trackLeft, 0f, width.toFloat(), height.toFloat(), 999f, 999f, trackPaint)

        // Draw thumb
        val thumbLeft = width - thumbWidth.toFloat() - (1 * density)
        canvas.drawRoundRect(thumbLeft, thumbTop, width.toFloat() - (1 * density), thumbTop + thumbHeight, 999f, 999f, thumbPaint)

        // Draw bubble
        if (isDragging && dragLabel != null) {
            val label = dragLabel!!
            val textBounds = Rect()
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val bubblePaddingH = 16 * density
            val bubblePaddingV = 10 * density
            val bubbleWidth = textBounds.width() + bubblePaddingH * 2
            val bubbleHeight = textBounds.height() + bubblePaddingV * 2
            val bubbleRight = width - bubbleMargin.toFloat()
            val bubbleLeft = bubbleRight - bubbleWidth
            val bubbleCenterY = thumbTop + thumbHeight / 2f
            val bubbleTop = (bubbleCenterY - bubbleHeight / 2f).coerceIn(0f, height - bubbleHeight)
            val bubbleBottom = bubbleTop + bubbleHeight

            canvas.drawRoundRect(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom, 999f, 999f, bubblePaint)
            canvas.drawText(label, bubbleLeft + bubbleWidth / 2f, bubbleTop + bubblePaddingV + textBounds.height(), textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (x < width - touchAreaWidth) return false
                isDragging = true
                showThumb()
                scrollTo(y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    scrollTo(y)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    dragLabel = null
                    onScrollEnd?.invoke()
                    postDelayed(hideRunnable, 900)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrollTo(y: Float) {
        val usableHeight = height - thumbHeight
        val progress = ((y - thumbHeight / 2f) / usableHeight).coerceIn(0f, 1f)
        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (itemCount > 0) {
            val targetPos = (progress * (itemCount - 1)).toInt()
            recyclerView.scrollToPosition(targetPos)
            dragLabel = entries.getOrNull(targetPos)?.toFastScrollDateLabel(context)
            invalidate()
        }
    }

    private fun GalleryGridEntry.toFastScrollDateLabel(context: Context): String {
        return when (this) {
            is GalleryGridEntry.Header -> title
            is GalleryGridEntry.Photo -> {
                val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                sdf.format(java.util.Date(photo.dateAdded))
            }
        }
    }
}

private class GalleryGridSpacingDecoration(
    private val spacingPx: Int
) : RecyclerView.ItemDecoration() {
    private val halfSpacingPx = spacingPx / 2

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        outRect.set(halfSpacingPx, halfSpacingPx, halfSpacingPx, halfSpacingPx)
    }
}

private class GalleryRecyclerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var entries: List<GalleryGridEntry> = emptyList()
    private var selectedTab: GalleryTab = GalleryTab.PHOTON
    private var viewModel: GalleryViewModel? = null
    private var selectedPhotoIds: Set<String> = emptySet()
    private var processingPhotos: Map<String, ProcessingPhoto> = emptyMap()
    private var thumbnailRefreshKeys: Map<String, Long> = emptyMap()
    private var isSelectionMode: Boolean = false
    private var isSelectionEnabled: Boolean = true
    private var aestheticScores: Map<String, Float>? = null
    private var isLoadingMore: Boolean = false
    private var isLandscape: Boolean = false
    private var rotationDegrees: Float = 0f
    private var onPhotoClick: (GalleryTab, Int) -> Unit = { _, _ -> }
    private var onLoadMore: () -> Unit = {}

    init {
        setHasStableIds(true)
    }

    fun bindState(
        entries: List<GalleryGridEntry>,
        selectedTab: GalleryTab,
        viewModel: GalleryViewModel,
        selectedPhotoIds: Set<String>,
        processingPhotos: Map<String, ProcessingPhoto>,
        isSelectionMode: Boolean,
        isSelectionEnabled: Boolean,
        aestheticScores: Map<String, Float>?,
        isLoadingMore: Boolean,
        isLandscape: Boolean,
        rotationDegrees: Float,
        onPhotoClick: (GalleryTab, Int) -> Unit,
        onLoadMore: () -> Unit
    ) {
        val oldEntries = this.entries
        val oldLoadingMore = this.isLoadingMore
        val oldSelectedPhotoIds = this.selectedPhotoIds
        val oldProcessingPhotos = this.processingPhotos
        val oldThumbnailRefreshKeys = this.thumbnailRefreshKeys
        val oldIsSelectionMode = this.isSelectionMode
        val oldIsSelectionEnabled = this.isSelectionEnabled
        val oldAestheticScores = this.aestheticScores
        val oldIsLandscape = this.isLandscape
        val oldRotationDegrees = this.rotationDegrees

        this.entries = entries
        this.selectedTab = selectedTab
        this.viewModel = viewModel
        this.selectedPhotoIds = selectedPhotoIds
        this.processingPhotos = processingPhotos
        // The final thumbnail can replace the placeholder while the capture remains read-only.
        val thumbnailRefreshKeys = viewModel.photoRefreshKeys.toMap()
        this.thumbnailRefreshKeys = thumbnailRefreshKeys
        this.isSelectionMode = isSelectionMode
        this.isSelectionEnabled = isSelectionEnabled
        this.aestheticScores = aestheticScores
        this.isLoadingMore = isLoadingMore
        this.isLandscape = isLandscape
        this.rotationDegrees = rotationDegrees
        this.onPhotoClick = onPhotoClick
        this.onLoadMore = onLoadMore

        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldEntries.size + if (oldLoadingMore) 1 else 0
            override fun getNewListSize(): Int = entries.size + if (isLoadingMore) 1 else 0

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldIsLoading = oldItemPosition >= oldEntries.size
                val newIsLoading = newItemPosition >= entries.size
                if (oldIsLoading && newIsLoading) return true
                if (oldIsLoading || newIsLoading) return false

                val oldEntry = oldEntries[oldItemPosition]
                val newEntry = entries[newItemPosition]
                return when {
                    oldEntry is GalleryGridEntry.Header && newEntry is GalleryGridEntry.Header -> oldEntry.key == newEntry.key
                    oldEntry is GalleryGridEntry.Photo && newEntry is GalleryGridEntry.Photo -> oldEntry.photo.id == newEntry.photo.id
                    else -> false
                }
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (oldItemPosition >= oldEntries.size || newItemPosition >= entries.size) return true

                val oldEntry = oldEntries[oldItemPosition]
                val newEntry = entries[newItemPosition]

                // If anything about the UI state changed, we should rebind
                if (oldIsSelectionMode != isSelectionMode || oldIsLandscape != isLandscape || oldRotationDegrees != rotationDegrees) return false

                return when {
                    oldEntry is GalleryGridEntry.Header && newEntry is GalleryGridEntry.Header ->
                        oldEntry == newEntry && oldIsSelectionEnabled == isSelectionEnabled &&
                            oldSelectedPhotoIds == selectedPhotoIds &&
                            oldProcessingPhotos.keys == processingPhotos.keys
                    oldEntry is GalleryGridEntry.Photo && newEntry is GalleryGridEntry.Photo -> {
                        val id = oldEntry.photo.id
                        val wasSelected = id in oldSelectedPhotoIds
                        val isSelected = id in selectedPhotoIds
                        val scoreKey = viewModel.aestheticScoreKey(newEntry.photo)
                        wasSelected == isSelected && oldEntry.photo == newEntry.photo &&
                            oldProcessingPhotos[id] == processingPhotos[id] &&
                            (processingPhotos[id]?.isDisplayReady != true ||
                                oldThumbnailRefreshKeys[id] == thumbnailRefreshKeys[id]) &&
                            (oldAestheticScores == null) == (aestheticScores == null) &&
                            oldAestheticScores?.get(scoreKey) == aestheticScores?.get(scoreKey)
                    }

                    else -> false
                }
            }
        })
        diffResult.dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = entries.size + if (isLoadingMore) 1 else 0

    override fun getItemId(position: Int): Long {
        if (position >= entries.size) return "loading_more".hashCode().toLong()
        return when (val entry = entries[position]) {
            is GalleryGridEntry.Header -> entry.key.hashCode().toLong()
            is GalleryGridEntry.Photo -> entry.photo.id.hashCode().toLong()
        }
    }

    override fun getItemViewType(position: Int): Int {
        if (position >= entries.size) return VIEW_TYPE_LOADING
        return when (entries[position]) {
            is GalleryGridEntry.Header -> VIEW_TYPE_HEADER
            is GalleryGridEntry.Photo -> VIEW_TYPE_PHOTO
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_gallery_header, parent, false)
            )

            VIEW_TYPE_LOADING -> LoadingHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_gallery_loading, parent, false)
            )

            else -> PhotoHolder(GalleryPhotoItemView(parent.context))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val params = (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)
            ?: StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        params.isFullSpan = position >= entries.size || entries[position].isFullSpan()
        holder.itemView.layoutParams = params

        if (position >= entries.size) {
            return
        }

        when (val entry = entries[position]) {
            is GalleryGridEntry.Header -> {
                val selectable = entry.photos.filterNot { it.id in processingPhotos }
                (holder as HeaderHolder).bind(
                    title = entry.title,
                    isSelectionMode = isSelectionMode,
                    isEnabled = isSelectionEnabled && selectable.isNotEmpty(),
                    isChecked = selectable.isNotEmpty() && selectable.all { it.id in selectedPhotoIds },
                    onClick = { viewModel?.togglePhotoGroupSelection(entry.photos) }
                )
            }

            is GalleryGridEntry.Photo -> {
                val photo = entry.photo
                val model = viewModel ?: return
                if (position == entries.lastIndex) {
                    onLoadMore()
                }
                (holder as PhotoHolder).bind(
                    photo = photo,
                    processingPhoto = processingPhotos[photo.id],
                    viewModel = model,
                    isSelected = photo.id in selectedPhotoIds,
                    isSelectionMode = isSelectionMode,
                    aestheticScores = aestheticScores,
                    isLandscape = isLandscape,
                    rotationDegrees = rotationDegrees,
                    scope = scope,
                    onClick = {
                        if (isSelectionMode) {
                            if (photo.id !in processingPhotos) model.togglePhotoSelection(photo)
                        } else {
                            model.setCurrentPhoto(entry.index)
                            onPhotoClick(selectedTab, entry.index)
                        }
                    },
                    onLongClick = {
                        if (photo.id !in processingPhotos) {
                            if (!isSelectionMode) {
                                model.enterSelectionMode()
                            }
                            model.togglePhotoSelection(photo)
                        }
                    }
                )
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is PhotoHolder) {
            holder.recycle()
        }
        super.onViewRecycled(holder)
    }

    private fun GalleryGridEntry.isFullSpan(): Boolean =
        this is GalleryGridEntry.Header ||
                (this is GalleryGridEntry.Photo && photo.shouldUseFullLineSpan())

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val titleView = view.findViewById<TextView>(R.id.gallery_header_title)
        private val selection = view.findViewById<CheckBox>(R.id.gallery_header_selection)

        fun bind(
            title: String,
            isSelectionMode: Boolean,
            isEnabled: Boolean,
            isChecked: Boolean,
            onClick: () -> Unit
        ) {
            titleView.text = title
            selection.contentDescription = title
            selection.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            selection.isEnabled = isEnabled
            selection.alpha = if (isEnabled) 1f else 0.38f
            selection.isChecked = isChecked
            selection.setButtonDrawable(
                if (isChecked) R.drawable.ic_gallery_check_circle else R.drawable.ic_gallery_radio_unchecked
            )
            selection.setOnClickListener { onClick() }
        }
    }
    private class LoadingHolder(view: View) : RecyclerView.ViewHolder(view)
    private class PhotoHolder(
        private val view: GalleryPhotoItemView
    ) : RecyclerView.ViewHolder(view) {
        private var job: Job? = null
        private var processingPhotoId: String? = null
        // The photo queued for aesthetic scoring by this cell, with the view model that queued it.
        private var scoringRequest: Pair<MediaData, GalleryViewModel>? = null

        fun bind(
            photo: MediaData,
            processingPhoto: ProcessingPhoto?,
            viewModel: GalleryViewModel,
            isSelected: Boolean,
            isSelectionMode: Boolean,
            aestheticScores: Map<String, Float>?,
            isLandscape: Boolean,
            rotationDegrees: Float,
            scope: CoroutineScope,
            onClick: () -> Unit,
            onLongClick: () -> Unit
        ) {
            job?.cancel()
            cancelScoring()
            if (processingPhoto == null && processingPhotoId == photo.id) {
                viewModel.invalidatePreviewCache(photo.id)
            }
            processingPhotoId = processingPhoto?.photo?.id
            val previewPlaceholder = processingPhoto?.takeUnless { it.isDisplayReady }
            view.bindStatic(
                photo = photo,
                viewModel = viewModel,
                isSelected = isSelected,
                isSelectionMode = isSelectionMode && processingPhoto == null,
                isLandscape = isLandscape,
                rotationDegrees = rotationDegrees,
                processingPhoto = processingPhoto,
                onClick = onClick,
                onLongClick = onLongClick
            )
            view.bindProcessingPreview(previewPlaceholder)
            val isScored = aestheticScores != null && photo.isImage && processingPhoto == null
            view.bindAestheticScore(
                if (isScored) aestheticScores?.get(viewModel.aestheticScoreKey(photo)) else null
            )
            if (isScored) {
                viewModel.requestAestheticScore(photo)
                scoringRequest = photo to viewModel
            }
            if (previewPlaceholder == null) {
                view.bindThumbnail(photo.id, processingPhoto?.thumbnail)
                job = scope.launch {
                    val bitmap = viewModel.getGridThumbnailBitmap(photo)
                    view.bindThumbnail(photo.id, bitmap)
                }
            }
        }

        private fun cancelScoring() {
            scoringRequest?.let { (photo, viewModel) -> viewModel.cancelAestheticScore(photo) }
            scoringRequest = null
        }

        fun recycle() {
            job?.cancel()
            job = null
            cancelScoring()
            processingPhotoId = null
            view.clearThumbnail()
        }
    }

    private companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_PHOTO = 1
        const val VIEW_TYPE_LOADING = 2
    }
}

private fun MediaData.shouldUseFullLineSpan(): Boolean {
    if (!isImage) return false
    val width = width.takeIf { it > 0 } ?: return false
    val height = height.takeIf { it > 0 } ?: return false
    return width.toFloat() / height.toFloat() >= 2.2f
}

private class GalleryPhotoItemView(context: Context) : FrameLayout(context) {
    private val contentLayer: FrameLayout
    private val imageView: ImageView
    private val selectionOverlay: View
    private val selectionIcon: ImageView
    private val videoBadge: LinearLayout
    private val videoDuration: TextView
    private val motionIcon: ImageView
    private val burstIcon: ImageView
    private val rawBadge: TextView
    private val importedBadge: TextView
    private val relatedBadge: View
    private val scoreBadge: TextView
    private var aspectRatio: Float = 1f
    private var boundPhotoId: String? = null
    private val processingShimmer = ProcessingPhotoShimmerView(context)

    init {
        LayoutInflater.from(context).inflate(R.layout.item_gallery_photo, this, true)
        clipToOutline = true
        background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_gallery_photo_item)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        contentLayer = findViewById(R.id.gallery_photo_content)
        imageView = findViewById(R.id.gallery_photo_image)
        selectionOverlay = findViewById(R.id.gallery_photo_selection_overlay)
        selectionIcon = findViewById(R.id.gallery_photo_selection_icon)
        videoBadge = findViewById(R.id.gallery_photo_video_badge)
        videoDuration = findViewById(R.id.gallery_photo_video_duration)
        motionIcon = findViewById(R.id.gallery_photo_motion_icon)
        burstIcon = findViewById(R.id.gallery_photo_burst_icon)
        rawBadge = findViewById(R.id.gallery_photo_raw_badge)
        importedBadge = findViewById(R.id.gallery_photo_imported_badge)
        relatedBadge = findViewById(R.id.gallery_photo_related_badge)
        scoreBadge = findViewById(R.id.gallery_photo_score_badge)
        contentLayer.addView(processingShimmer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        processingShimmer.visibility = GONE
        clipChildren = false
        clipToPadding = false
    }

    fun bindStatic(
        photo: MediaData,
        viewModel: GalleryViewModel,
        isSelected: Boolean,
        isSelectionMode: Boolean,
        isLandscape: Boolean,
        rotationDegrees: Float,
        processingPhoto: ProcessingPhoto?,
        onClick: () -> Unit,
        onLongClick: () -> Unit
    ) {
        boundPhotoId = photo.id
        aspectRatio = photo.galleryAspectRatio(isLandscape)
        imageView.dispose()
        imageView.setImageDrawable(null)
        selectionOverlay.visibility = if (isSelectionMode && isSelected) VISIBLE else GONE
        selectionIcon.visibility = if (isSelectionMode) VISIBLE else GONE
        selectionIcon.setImageResource(
            if (isSelected) R.drawable.ic_gallery_check_circle else R.drawable.ic_gallery_radio_unchecked
        )

        videoBadge.visibility = if (photo.isVideo) VISIBLE else GONE
        videoDuration.text = photo.getFormattedDuration()
        motionIcon.visibility = if (photo.isMotionPhoto) VISIBLE else GONE
        burstIcon.visibility = if (photo.isBurstPhoto) VISIBLE else GONE
        val isRawPhoto = if (processingPhoto != null) {
            processingPhoto.isDisplayReady && processingPhoto.isRawSource
        } else {
            when (viewModel.selectedTab) {
                GalleryTab.PHOTON -> viewModel.isRawInGallery(photo.id)
                GalleryTab.SYSTEM -> photo.isSystemRawImage()
                GalleryTab.AR -> false
            }
        }
        rawBadge.visibility = if (photo.isImage && isRawPhoto) VISIBLE else GONE
        rawBadge.text = context.getString(R.string.gallery_raw_badge)
        importedBadge.visibility =
            if (viewModel.selectedTab == GalleryTab.PHOTON && photo.sourceUri != null) VISIBLE else GONE
        importedBadge.text = context.getString(R.string.imported)
        relatedBadge.visibility =
            if (viewModel.selectedTab == GalleryTab.SYSTEM && photo.relatedPhoto != null) VISIBLE else GONE

        setOnClickListener { onClick() }
        setOnLongClickListener {
            onLongClick()
            true
        }

        val targetDegrees = if (rotationDegrees != 0f) rotationDegrees - 180f else 0f
        if (contentLayer.rotation != targetDegrees) {
            contentLayer.animate()
                .rotation(targetDegrees)
                .setDuration(300)
                .start()
        }
        requestLayout()
    }

    fun bindThumbnail(photoId: String, bitmap: Bitmap?) {
        if (boundPhotoId != photoId || bitmap == null || bitmap.isRecycled) return
        val bitmapAspectRatio = bitmap.galleryBitmapAspectRatio()
        if (abs(aspectRatio - bitmapAspectRatio) > 0.01f) {
            aspectRatio = bitmapAspectRatio
            requestLayout()
        }
        imageView.setImageBitmap(bitmap)
    }

    /** Shows [score] tinted by its tier; hidden when null. */
    fun bindAestheticScore(score: Float?) {
        if (score == null) {
            scoreBadge.visibility = GONE
            return
        }
        scoreBadge.text = formatAestheticScore(score)
        scoreBadge.setTextColor(AestheticTier.of(score).argb)
        scoreBadge.contentDescription = context.getString(R.string.gallery_aesthetic_score) + " " + scoreBadge.text
        scoreBadge.visibility = VISIBLE
    }

    fun bindProcessingPreview(processingPhoto: ProcessingPhoto?) {
        processingShimmer.visibility = if (processingPhoto == null) GONE else VISIBLE
        processingShimmer.contentDescription = if (processingPhoto == null) null
            else context.getString(R.string.gallery_photo_processing)
        if (processingPhoto == null) return
        val thumbnail = processingPhoto.thumbnail?.takeUnless { it.isRecycled }
        if (thumbnail != null) {
            bindThumbnail(processingPhoto.photo.id, thumbnail)
        } else {
            imageView.load(processingPhoto.photo.thumbnailUri)
        }
        processingShimmer.invalidate()
    }

    fun clearThumbnail() {
        boundPhotoId = null
        processingShimmer.visibility = GONE
        imageView.dispose()
        imageView.setImageDrawable(null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = (width / aspectRatio.coerceAtLeast(0.1f)).toInt().coerceAtLeast(1)

        setMeasuredDimension(width, height)

        val isRotated = OrientationObserver.isUiLandscape
        val childWidth: Int
        val childHeight: Int

        if (isRotated) {
            childWidth = height
            childHeight = width
        } else {
            childWidth = width
            childHeight = height
        }

        val childWidthSpec = MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY)

        // Measure contentLayer and other potential children
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) {
                child.measure(childWidthSpec, childHeightSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) {
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight
                val childLeft = (width - childWidth) / 2
                val childTop = (height - childHeight) / 2
                child.layout(childLeft, childTop, childLeft + childWidth, childTop + childHeight)
            }
        }
    }
}

private fun Bitmap.galleryBitmapAspectRatio(): Float {
    val resolvedWidth = width.takeIf { it > 0 } ?: return 1f
    val resolvedHeight = height.takeIf { it > 0 } ?: return 1f
    return if (OrientationObserver.isUiLandscape) {
        resolvedHeight.toFloat() / resolvedWidth.toFloat()
    } else {
        resolvedWidth.toFloat() / resolvedHeight.toFloat()
    }
}

private fun MediaData.isSystemRawImage(): Boolean {
    if (!isImage) return false
    if (GalleryRawSource.isImportable(displayName, mimeType)) return true
    return displayName.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .let { extension ->
            extension in setOf("cr2", "nrw", "orf", "pef", "raf", "srw")
        }
}

private fun MediaData.galleryAspectRatio(isLandscape: Boolean): Float {
    val rawWidth = if (isVideo) {
        width
    } else {
        width
    }
    val rawHeight = if (isVideo) {
        height
    } else {
        height
    }
    val rotationDegrees = if (isVideo) metadata?.rotationDegrees ?: 0 else 0
    val shouldSwapDimensions = rotationDegrees == 90 || rotationDegrees == 270
    val resolvedWidth = if (shouldSwapDimensions) rawHeight else rawWidth
    val resolvedHeight = if (shouldSwapDimensions) rawWidth else rawHeight
    return if (resolvedWidth > 0 && resolvedHeight > 0) {
        if (isLandscape) {
            resolvedHeight.toFloat() / resolvedWidth.toFloat()
        } else {
            resolvedWidth.toFloat() / resolvedHeight.toFloat()
        }
    } else {
        1f
    }
}


@Composable
private fun CloudSortControl(
    taken: Boolean,
    desc: Boolean,
    onChanged: (Boolean, Boolean) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val blue = Color(0xFF2F80ED)
    val inactive = Color(0xFF9AA0A6)
    Box {
        IconButton(onClick = { open = true }) {
            Text("⇅", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(true to "拍摄时间", false to "添加时间").forEach { (modeTaken, label) ->
                val active = taken == modeTaken
                DropdownMenuItem(
                    onClick = {
                        onChanged(modeTaken, if (active) desc else true)
                        open = false
                    },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
                            Text(
                                "↑",
                                color = if (active && !desc) blue else inactive,
                                fontSize = 20.sp,
                                modifier = Modifier
                                    .clickable {
                                        onChanged(modeTaken, false)
                                        open = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                            Text(
                                "↓",
                                color = if (active && desc) blue else inactive,
                                fontSize = 20.sp,
                                modifier = Modifier
                                    .clickable {
                                        onChanged(modeTaken, true)
                                        open = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    },
                )
            }
        }
    }
}
