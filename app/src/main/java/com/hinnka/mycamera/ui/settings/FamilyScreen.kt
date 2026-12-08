package com.hinnka.mycamera.ui.settings

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.dimerry.artrack.Backend
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

private val FamilyCardColor = Color.White.copy(alpha = 0.05f)
private val FamilyDividerColor = Color.White.copy(alpha = 0.08f)

private fun canManageFamily(family: Backend.Family): Boolean =
    family.role.equals("owner", ignoreCase = true) ||
        family.role.equals("admin", ignoreCase = true)

private fun canWriteFamily(family: Backend.Family): Boolean =
    canManageFamily(family) || family.role.equals("editor", ignoreCase = true)

/**
 * 家庭：成员与家庭相册。
 *
 * 与「服务器与账号」一致，全部使用 Photon 的设置页视觉；
 * 管理员或家庭创建者可以改名、清空相册、删除家庭和移出成员。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FamilyScreen(
    viewModel: CameraViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backend = remember(context) { Backend(context) }
    val imageRepo = remember(context, backend) { FamilyImageRepo(context, backend) }

    var families by remember { mutableStateOf<List<Backend.Family>>(emptyList()) }
    var loadingFamilies by remember { mutableStateOf(true) }
    var familiesError by remember { mutableStateOf<String?>(null) }
    var isGlobalAdmin by remember { mutableStateOf(backend.isAdmin()) }
    var myUserId by remember { mutableStateOf(backend.userId()) }

    var current by remember { mutableStateOf<Backend.Family?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf<String?>(null) }

    var pickerOwner by remember { mutableStateOf<Backend.FamilyMember?>(null) }
    var pickerPhotos by remember { mutableStateOf<List<Backend.FamilyPhoto>>(emptyList()) }
    var pickerSelected by remember { mutableStateOf<List<String>>(emptyList()) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    var addingPhotos by remember { mutableStateOf(false) }

    var showCreateDialog by remember { mutableStateOf(false) }
    var createRunning by remember { mutableStateOf(false) }

    var renameTarget by remember { mutableStateOf<Backend.Family?>(null) }
    var renameRunning by remember { mutableStateOf(false) }

    var deleteTarget by remember { mutableStateOf<Backend.Family?>(null) }
    var deleteRunning by remember { mutableStateOf(false) }

    var clearTarget by remember { mutableStateOf<Backend.Family?>(null) }
    var clearRunning by remember { mutableStateOf(false) }

    var removeMemberTarget by remember {
        mutableStateOf<Pair<Backend.Family, Backend.FamilyMember>?>(null)
    }
    var removeMemberRunning by remember { mutableStateOf(false) }

    var accountCandidates by remember { mutableStateOf<List<Backend.Account>>(emptyList()) }
    var showAddMemberDialog by remember { mutableStateOf(false) }
    var loadingAccounts by remember { mutableStateOf(false) }
    var addMemberRunning by remember { mutableStateOf(false) }

    var showMemberPicker by remember { mutableStateOf(false) }
    var viewerPhoto by remember { mutableStateOf<Backend.FamilyPhoto?>(null) }
    var removePhotoTarget by remember { mutableStateOf<Backend.FamilyPhoto?>(null) }
    var removePhotoRunning by remember { mutableStateOf(false) }

    val toast: (String) -> Unit = { message ->
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun errorText(t: Throwable): String {
        val message = t.message
        return if (message.isNullOrBlank()) {
            context.getString(R.string.family_action_failed, t.javaClass.simpleName)
        } else {
            message
        }
    }

    fun loadFamilies() {
        loadingFamilies = true
        familiesError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val me = backend.me()
                    me to backend.families()
                }
            }
            loadingFamilies = false
            result.onSuccess { (me, list) ->
                isGlobalAdmin = me.isAdmin()
                myUserId = me.id.ifBlank { backend.userId() }
                families = list
                familiesError = null
            }.onFailure { t ->
                familiesError = errorText(t)
            }
        }
    }

    fun loadDetail(family: Backend.Family) {
        val id = family.id
        detailLoading = true
        detailError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { backend.familyDetail(id) }
            }
            detailLoading = false
            result.onSuccess { detail ->
                if (current?.id != id) return@onSuccess
                detail.name = family.name
                detail.role = family.role
                detail.memberCount = detail.members.size
                detail.photoCount = detail.album.size
                current = detail
            }.onFailure { t ->
                if (current?.id == id) detailError = errorText(t)
            }
        }
    }

    fun openFamily(family: Backend.Family) {
        current = family
        loadDetail(family)
    }

    fun reloadDetail(family: Backend.Family) {
        if (current?.id == family.id) loadDetail(family)
    }

    fun goBack() {
        when {
            pickerOwner != null -> {
                pickerOwner = null
                pickerPhotos = emptyList()
                pickerSelected = emptyList()
                pickerError = null
                pickerLoading = false
            }

            current != null -> {
                current = null
                detailError = null
                detailLoading = false
            }

            else -> onBack()
        }
    }

    fun openPicker(member: Backend.FamilyMember) {
        val family = current ?: return
        pickerOwner = member
        pickerPhotos = emptyList()
        pickerSelected = emptyList()
        pickerError = null
        pickerLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { backend.memberPhotos(family.id, member.id) }
            }
            pickerLoading = false
            if (pickerOwner?.id != member.id) return@launch
            result.onSuccess { photos ->
                pickerPhotos = photos.sortedByDescending { it.createdAt }
            }.onFailure { t ->
                pickerError = errorText(t)
            }
        }
    }

    fun startAddPhotos() {
        val family = current ?: return
        if (!canWriteFamily(family)) return
        if (family.members.isEmpty()) {
            toast(context.getString(R.string.family_no_members))
            return
        }
        if (isGlobalAdmin && family.members.size > 1) {
            showMemberPicker = true
            return
        }
        val self = family.members.firstOrNull { it.id == myUserId }
        val target = self ?: family.members.firstOrNull() ?: return
        openPicker(target)
    }

    fun addSelectedToAlbum() {
        val family = current ?: return
        if (pickerSelected.isEmpty()) {
            toast(context.getString(R.string.family_select_photos_first))
            return
        }
        if (addingPhotos) return
        addingPhotos = true
        val ids = pickerSelected
        scope.launch {
            val errors = withContext(Dispatchers.IO) {
                ids.mapNotNull { id -> backend.addToAlbum(family.id, id) }
            }
            addingPhotos = false
            if (errors.isNotEmpty()) {
                toast(errors.first())
            } else {
                toast(context.getString(R.string.family_added_to_album))
            }
            pickerSelected = emptyList()
            pickerOwner = null
            reloadDetail(family)
        }
    }

    fun createFamily(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            toast(context.getString(R.string.family_name_required))
            return
        }
        if (createRunning) return
        createRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.createFamily(trimmed) }
            createRunning = false
            if (error != null) {
                toast(error)
            } else {
                showCreateDialog = false
                toast(context.getString(R.string.family_create_success))
                loadFamilies()
            }
        }
    }

    fun renameFamily(target: Backend.Family, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            toast(context.getString(R.string.family_name_required))
            return
        }
        if (renameRunning) return
        renameRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.renameFamily(target.id, trimmed) }
            renameRunning = false
            if (error != null) {
                toast(error)
            } else {
                renameTarget = null
                toast(context.getString(R.string.family_rename_success))
                families = families.map { if (it.id == target.id) it.apply { this.name = trimmed } else it }
                current?.let { detail ->
                    if (detail.id == target.id) {
                        current = familyWithName(detail, trimmed)
                    }
                }
                loadFamilies()
            }
        }
    }

    fun deleteFamily(target: Backend.Family) {
        if (deleteRunning) return
        deleteRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.deleteFamily(target.id) }
            deleteRunning = false
            if (error != null) {
                toast(error)
            } else {
                deleteTarget = null
                current = null
                detailError = null
                toast(context.getString(R.string.family_delete_success))
                loadFamilies()
            }
        }
    }

    fun clearAlbum(target: Backend.Family) {
        if (clearRunning) return
        clearRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.clearAlbum(target.id) }
            clearRunning = false
            if (error != null) {
                toast(error)
            } else {
                clearTarget = null
                toast(context.getString(R.string.family_clear_album_success))
                reloadDetail(target)
            }
        }
    }

    fun removeMember(target: Backend.Family, member: Backend.FamilyMember) {
        if (removeMemberRunning) return
        removeMemberRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.removeMember(target.id, member.id) }
            removeMemberRunning = false
            if (error != null) {
                toast(error)
            } else {
                removeMemberTarget = null
                toast(context.getString(R.string.family_remove_member_success))
                reloadDetail(target)
            }
        }
    }

    fun requestAddMember(target: Backend.Family) {
        if (loadingAccounts) return
        loadingAccounts = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { backend.accounts() }
            }
            loadingAccounts = false
            result.onSuccess { accounts ->
                val candidates = accounts.filter { account ->
                    target.members.none { member -> member.id == account.id }
                }
                if (candidates.isEmpty()) {
                    toast(context.getString(R.string.family_no_accounts))
                } else {
                    accountCandidates = candidates
                    showAddMemberDialog = true
                }
            }.onFailure { t ->
                toast(errorText(t))
            }
        }
    }

    fun addMember(target: Backend.Family, account: Backend.Account, role: String) {
        if (addMemberRunning) return
        addMemberRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { backend.addMember(target.id, account.username, role) }
            addMemberRunning = false
            if (error != null) {
                toast(error)
            } else {
                showAddMemberDialog = false
                toast(context.getString(R.string.family_member_added))
                reloadDetail(target)
            }
        }
    }

    fun removePhoto(target: Backend.FamilyPhoto) {
        val family = current ?: return
        if (removePhotoRunning) return
        removePhotoRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                backend.removeFromAlbum(family.id, target.id)
            }
            removePhotoRunning = false
            if (error != null) {
                toast(error)
            } else {
                removePhotoTarget = null
                toast(context.getString(R.string.family_remove_photo_success))
                reloadDetail(family)
            }
        }
    }

    BackHandler { goBack() }
    LaunchedEffect(Unit) { loadFamilies() }

    val title = when {
        pickerOwner != null ->
            stringResource(R.string.family_picker_title, pickerOwner?.name().orEmpty())
        current != null -> current?.name.orEmpty()
        else -> stringResource(R.string.settings_ar_family)
    }
    val family = current

    Column(
        modifier = modifier
            .fillMaxSize()
            .settingsBackground(viewModel)
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                IconButton(onClick = ::goBack, modifier = Modifier.autoRotate()) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = Color.White
                    )
                }
            },
            actions = {
                when {
                    pickerOwner != null -> {
                        TextButton(
                            onClick = ::addSelectedToAlbum,
                            enabled = pickerSelected.isNotEmpty() && !addingPhotos
                        ) {
                            if (addingPhotos) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = AccentColor,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.family_add_to_album),
                                    color = if (pickerSelected.isNotEmpty()) {
                                        AccentColor
                                    } else {
                                        Color.White.copy(alpha = 0.35f)
                                    }
                                )
                            }
                        }
                    }

                    family != null -> {
                        val canRename = canManageFamily(family)
                        val canClear = canWriteFamily(family) && family.album.isNotEmpty()
                        val canDelete = canManageFamily(family)
                        if (canRename || canClear || canDelete) {
                            FamilyManageMenu(
                                canRename = canRename,
                                canClear = canClear,
                                canDelete = canDelete,
                                onRename = { renameTarget = family },
                                onClear = { clearTarget = family },
                                onDelete = { deleteTarget = family }
                            )
                        }
                    }

                    else -> {
                        TextButton(onClick = { showCreateDialog = true }) {
                            Text(
                                text = stringResource(R.string.family_new),
                                color = AccentColor
                            )
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val picker = pickerOwner
            when {
                picker != null -> FamilyPickerBody(
                    photos = pickerPhotos,
                    selectedIds = pickerSelected,
                    loading = pickerLoading,
                    error = pickerError,
                    imageRepo = imageRepo,
                    onRetry = { pickerOwner?.let(::openPicker) },
                    onToggle = { photo ->
                        pickerSelected = if (pickerSelected.contains(photo.id)) {
                            pickerSelected - photo.id
                        } else {
                            pickerSelected + photo.id
                        }
                    }
                )

                family != null -> FamilyDetailBody(
                    family = family,
                    loading = detailLoading,
                    error = detailError,
                    isGlobalAdmin = isGlobalAdmin,
                    myUserId = myUserId,
                    imageRepo = imageRepo,
                    onRetry = { loadDetail(family) },
                    onAddMember = { requestAddMember(family) },
                    onAddPhotos = ::startAddPhotos,
                    onRemoveMember = { member -> removeMemberTarget = family to member },
                    onOpenMemberPhotos = { member ->
                        if (canWriteFamily(family) &&
                            (isGlobalAdmin || member.id == myUserId)
                        ) {
                            openPicker(member)
                        }
                    },
                    onOpenPhoto = { viewerPhoto = it }
                )

                else -> FamilyListBody(
                    families = families,
                    loading = loadingFamilies,
                    error = familiesError,
                    onRetry = ::loadFamilies,
                    onOpen = ::openFamily
                )
            }
        }
    }

    if (showCreateDialog) {
        FamilyNameDialog(
            title = stringResource(R.string.family_create_title),
            initialName = "",
            confirmText = stringResource(R.string.family_create_title),
            running = createRunning,
            onDismiss = { if (!createRunning) showCreateDialog = false },
            onConfirm = ::createFamily
        )
    }

    renameTarget?.let { target ->
        FamilyNameDialog(
            title = stringResource(R.string.family_rename_title),
            initialName = target.name,
            confirmText = stringResource(R.string.save),
            running = renameRunning,
            onDismiss = { if (!renameRunning) renameTarget = null },
            onConfirm = { name -> renameFamily(target, name) }
        )
    }

    deleteTarget?.let { target ->
        FamilyConfirmDialog(
            title = stringResource(R.string.family_delete_title),
            message = stringResource(R.string.family_delete_message, target.name),
            confirmText = stringResource(R.string.delete),
            danger = true,
            running = deleteRunning,
            onDismiss = { if (!deleteRunning) deleteTarget = null },
            onConfirm = { deleteFamily(target) }
        )
    }

    clearTarget?.let { target ->
        FamilyConfirmDialog(
            title = stringResource(R.string.family_clear_album_title),
            message = stringResource(R.string.family_clear_album_message, target.name),
            confirmText = stringResource(R.string.family_clear_album),
            danger = true,
            running = clearRunning,
            onDismiss = { if (!clearRunning) clearTarget = null },
            onConfirm = { clearAlbum(target) }
        )
    }

    removeMemberTarget?.let { (target, member) ->
        FamilyConfirmDialog(
            title = stringResource(R.string.family_remove_member_title),
            message = stringResource(
                R.string.family_remove_member_message,
                member.name(),
                target.name
            ),
            confirmText = stringResource(R.string.family_remove_member),
            danger = true,
            running = removeMemberRunning,
            onDismiss = { if (!removeMemberRunning) removeMemberTarget = null },
            onConfirm = { removeMember(target, member) }
        )
    }

    removePhotoTarget?.let { photo ->
        FamilyConfirmDialog(
            title = stringResource(R.string.family_remove_photo_title),
            message = stringResource(R.string.family_remove_photo_message),
            confirmText = stringResource(R.string.family_remove_photo),
            danger = true,
            running = removePhotoRunning,
            onDismiss = { if (!removePhotoRunning) removePhotoTarget = null },
            onConfirm = { removePhoto(photo) }
        )
    }

    if (showAddMemberDialog) {
        val target = family
        if (target == null) {
            showAddMemberDialog = false
        } else {
            AddMemberDialog(
                candidates = accountCandidates,
                running = addMemberRunning,
                onDismiss = { if (!addMemberRunning) showAddMemberDialog = false },
                onSelect = { account, role -> addMember(target, account, role) }
            )
        }
    }

    if (showMemberPicker) {
        val target = family
        if (target != null) {
            MemberPickerDialog(
                members = target.members,
                onDismiss = { showMemberPicker = false },
                onSelect = { member ->
                    showMemberPicker = false
                    openPicker(member)
                }
            )
        } else {
            showMemberPicker = false
        }
    }

    viewerPhoto?.let { photo ->
        FamilyPhotoViewerDialog(
            photo = photo,
            title = photoTitle(context, photo),
            imageRepo = imageRepo,
            canRemove = family != null && canWriteFamily(family),
            onRemove = {
                removePhotoTarget = photo
                viewerPhoto = null
            },
            onDismiss = { viewerPhoto = null }
        )
    }
}

private fun familyWithName(source: Backend.Family, name: String): Backend.Family {
    val copy = Backend.Family()
    copy.id = source.id
    copy.name = name
    copy.ownerId = source.ownerId
    copy.role = source.role
    copy.createdAt = source.createdAt
    copy.memberCount = source.memberCount
    copy.photoCount = source.photoCount
    copy.members.addAll(source.members)
    copy.album.addAll(source.album)
    return copy
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FamilyManageMenu(
    canRename: Boolean,
    canClear: Boolean,
    canDelete: Boolean,
    onRename: () -> Unit,
    onClear: () -> Unit,
    onDelete: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.family_manage),
                tint = Color.White
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (canRename) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.family_rename_title)) },
                    onClick = {
                        expanded = false
                        onRename()
                    }
                )
            }
            if (canClear) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.family_clear_album)) },
                    onClick = {
                        expanded = false
                        onClear()
                    }
                )
            }
            if (canDelete) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.family_delete_title)) },
                    onClick = {
                        expanded = false
                        onDelete()
                    }
                )
            }
        }
    }
}

@Composable
private fun FamilyListBody(
    families: List<Backend.Family>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onOpen: (Backend.Family) -> Unit
) {
    when {
        loading && families.isEmpty() -> CenterLoading()
        error != null && families.isEmpty() -> CenterError(error, onRetry)
        families.isEmpty() -> CenterHint(stringResource(R.string.family_empty))
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(families, key = { it.id }) { family ->
                FamilyCard(family = family, onClick = { onOpen(family) })
            }
        }
    }
}

@Composable
private fun FamilyCard(
    family: Backend.Family,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FamilyCardColor)
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = family.name,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.45f)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(
                R.string.family_meta,
                family.memberCount,
                family.photoCount
            ),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
    }
}

@Composable
private fun FamilyDetailBody(
    family: Backend.Family,
    loading: Boolean,
    error: String?,
    isGlobalAdmin: Boolean,
    myUserId: String,
    imageRepo: FamilyImageRepo,
    onRetry: () -> Unit,
    onAddMember: () -> Unit,
    onAddPhotos: () -> Unit,
    onRemoveMember: (Backend.FamilyMember) -> Unit,
    onOpenMemberPhotos: (Backend.FamilyMember) -> Unit,
    onOpenPhoto: (Backend.FamilyPhoto) -> Unit
) {
    val empty = family.members.isEmpty() && family.album.isEmpty()
    val memberNames = family.members.associate { it.id to it.name() }
    when {
        loading && empty -> CenterLoading()
        error != null && empty -> CenterError(error, onRetry)
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                FamilyMembersSection(
                    family = family,
                    isGlobalAdmin = isGlobalAdmin,
                    myUserId = myUserId,
                    onAddMember = onAddMember,
                    onRemoveMember = onRemoveMember,
                    onOpenMemberPhotos = onOpenMemberPhotos
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.family_album, family.album.size),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    if (canWriteFamily(family)) {
                        TextButton(onClick = onAddPhotos) {
                            Text(
                                text = stringResource(R.string.family_add_photos),
                                color = AccentColor
                            )
                        }
                    }
                }
            }

            if (family.album.isEmpty()) {
                item {
                    Text(
                        text = stringResource(
                            if (canWriteFamily(family)) {
                                R.string.family_album_empty_action
                            } else {
                                R.string.family_album_empty
                            }
                        ),
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 28.dp)
                    )
                }
            } else {
                items(family.album.chunked(3)) { rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rowPhotos.forEach { photo ->
                            FamilyAlbumCell(
                                photo = photo,
                                imageRepo = imageRepo,
                                ownerName = if (isGlobalAdmin) {
                                    memberNames[photo.ownerId]
                                        ?: photo.ownerName.takeIf { it.isNotBlank() }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                onClick = { onOpenPhoto(photo) }
                            )
                        }
                        repeat(3 - rowPhotos.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun FamilyMembersSection(
    family: Backend.Family,
    isGlobalAdmin: Boolean,
    myUserId: String,
    onAddMember: () -> Unit,
    onRemoveMember: (Backend.FamilyMember) -> Unit,
    onOpenMemberPhotos: (Backend.FamilyMember) -> Unit
) {
    val canManage = canManageFamily(family)
    val canPick = canWriteFamily(family)
    val showAddMember = canManage && isGlobalAdmin
    SettingsSection(title = stringResource(R.string.family_members, family.members.size)) {
        if (family.members.isEmpty()) {
            Text(
                text = stringResource(R.string.family_no_members),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 13.sp,
                modifier = Modifier.padding(16.dp)
            )
        } else {
            family.members.forEachIndexed { index, member ->
                if (index > 0) {
                    HorizontalDivider(color = FamilyDividerColor)
                }
                FamilyMemberRow(
                    member = member,
                    isMe = member.id == myUserId,
                    canRemove = canManage &&
                        !member.role.equals("owner", ignoreCase = true) &&
                        member.id != myUserId,
                    canOpenPhotos = canPick && (isGlobalAdmin || member.id == myUserId),
                    onOpenPhotos = { onOpenMemberPhotos(member) },
                    onRemove = { onRemoveMember(member) }
                )
            }
        }
        if (showAddMember) {
            HorizontalDivider(color = FamilyDividerColor)
            FamilyActionRow(
                title = stringResource(R.string.family_add_member),
                onClick = onAddMember
            )
        }
    }
}

@Composable
private fun FamilyMemberRow(
    member: Backend.FamilyMember,
    isMe: Boolean,
    canRemove: Boolean,
    canOpenPhotos: Boolean,
    onOpenPhotos: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (canOpenPhotos) {
                    Modifier.clickable(onClick = onOpenPhotos)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(AccentColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = member.name().take(1).ifBlank { "?" },
                color = OnAccentColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = member.name(),
                color = Color.White,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val roleText = roleLabel(member.role)
            Text(
                text = if (isMe) {
                    roleText + " · " + stringResource(R.string.family_me)
                } else {
                    roleText
                },
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp
            )
        }
        if (canRemove) {
            TextButton(onClick = onRemove) {
                Text(
                    text = stringResource(R.string.family_remove_member),
                    color = Color(0xFFFF8A80),
                    fontSize = 12.sp
                )
            }
        } else if (canOpenPhotos) {
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.45f)
            )
        }
    }
}

@Composable
private fun FamilyActionRow(
    title: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = null,
            tint = AccentColor,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            color = AccentColor,
            fontSize = 15.sp
        )
    }
}

@Composable
private fun FamilyAlbumCell(
    photo: Backend.FamilyPhoto,
    imageRepo: FamilyImageRepo,
    ownerName: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
    ) {
        FamilyThumb(
            photo = photo,
            imageRepo = imageRepo,
            modifier = Modifier.fillMaxSize()
        )
        if (!ownerName.isNullOrBlank()) {
            Text(
                text = ownerName,
                color = Color.White,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun FamilyPickerBody(
    photos: List<Backend.FamilyPhoto>,
    selectedIds: List<String>,
    loading: Boolean,
    error: String?,
    imageRepo: FamilyImageRepo,
    onRetry: () -> Unit,
    onToggle: (Backend.FamilyPhoto) -> Unit
) {
    when {
        loading -> CenterLoading()
        error != null -> CenterError(error, onRetry)
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.family_picker_tip),
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            if (photos.isEmpty()) {
                item { CenterHint(stringResource(R.string.family_picker_empty)) }
            } else {
                items(photos.chunked(3)) { rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rowPhotos.forEach { photo ->
                            FamilyPickerCell(
                                photo = photo,
                                imageRepo = imageRepo,
                                selectedIndex = selectedIds.indexOf(photo.id),
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                onClick = { onToggle(photo) }
                            )
                        }
                        repeat(3 - rowPhotos.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun FamilyPickerCell(
    photo: Backend.FamilyPhoto,
    imageRepo: FamilyImageRepo,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val selected = selectedIndex >= 0
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
    ) {
        FamilyThumb(
            photo = photo,
            imageRepo = imageRepo,
            modifier = Modifier.fillMaxSize()
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AccentColor.copy(alpha = 0.28f))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(AccentColor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = (selectedIndex + 1).toString(),
                    color = OnAccentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun FamilyThumb(
    photo: Backend.FamilyPhoto,
    imageRepo: FamilyImageRepo,
    modifier: Modifier = Modifier
) {
    var file by remember(photo.id, photo.imageName) { mutableStateOf<File?>(null) }
    var attempted by remember(photo.id, photo.imageName) { mutableStateOf(false) }
    LaunchedEffect(photo.id, photo.imageName) {
        file = imageRepo.thumb(photo)
        attempted = true
    }
    val image = file
    if (image != null) {
        AsyncImage(
            model = image,
            contentDescription = photoTitle(LocalContext.current, photo),
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else if (attempted) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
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

@Composable
private fun CenterLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = AccentColor)
    }
}

@Composable
private fun CenterError(message: String, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = message,
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onRetry) {
                Text(stringResource(R.string.refresh))
            }
        }
    }
}

@Composable
private fun CenterHint(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 64.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun FamilyNameDialog(
    title: String,
    initialName: String,
    confirmText: String,
    running: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    label = { Text(stringResource(R.string.family_name_hint)) },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                    colors = familyTextFieldColors()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "${name.length}/40",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !running && name.isNotBlank(),
                onClick = { onConfirm(name) }
            ) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = AccentColor,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(confirmText)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !running, onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = Color(0xFF2D2D2D),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

@Composable
private fun FamilyConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    danger: Boolean,
    running: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                enabled = !running,
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (danger) Color(0xFFFF8A80) else AccentColor
                )
            ) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = AccentColor,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(confirmText)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !running, onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = Color(0xFF2D2D2D),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

@Composable
private fun AddMemberDialog(
    candidates: List<Backend.Account>,
    running: Boolean,
    onDismiss: () -> Unit,
    onSelect: (Backend.Account, String) -> Unit
) {
    var role by remember { mutableStateOf("viewer") }
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text(stringResource(R.string.family_add_member_title)) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("viewer", "editor").forEach { r ->
                        val on = role == r
                        Text(
                            text = roleLabel(r),
                            color = if (on) OnAccentColor else Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (on) AccentColor else Color.White.copy(alpha = 0.1f))
                                .clickable(enabled = !running) { role = r }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(candidates, key = { it.id }) { account ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !running) { onSelect(account, role) }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = account.name(),
                                color = Color.White,
                                fontSize = 15.sp
                            )
                            Text(
                                text = account.username,
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            text = roleLabel(account.role),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 12.sp
                        )
                    }
                    HorizontalDivider(color = FamilyDividerColor)
                }
            }
            }
        },
        confirmButton = {
            TextButton(enabled = !running, onClick = onDismiss) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = AccentColor,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
        containerColor = Color(0xFF2D2D2D),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

@Composable
private fun MemberPickerDialog(
    members: List<Backend.FamilyMember>,
    onDismiss: () -> Unit,
    onSelect: (Backend.FamilyMember) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.family_choose_member)) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(members, key = { it.id }) { member ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(member) }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.name(),
                                color = Color.White,
                                fontSize = 15.sp
                            )
                            Text(
                                text = member.username,
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            text = roleLabel(member.role),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 12.sp
                        )
                    }
                    HorizontalDivider(color = FamilyDividerColor)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = Color(0xFF2D2D2D),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

@Composable
private fun FamilyPhotoViewerDialog(
    photo: Backend.FamilyPhoto,
    title: String,
    imageRepo: FamilyImageRepo,
    canRemove: Boolean,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    var file by remember(photo.id) { mutableStateOf<File?>(null) }
    var loading by remember(photo.id) { mutableStateOf(true) }
    var failed by remember(photo.id) { mutableStateOf(false) }

    LaunchedEffect(photo.id) {
        val full = imageRepo.full(photo)
        file = full
        failed = full == null
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            val image = file
            when {
                image != null -> AsyncImage(
                    model = image,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 64.dp, bottom = 88.dp)
                )

                loading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = AccentColor
                )

                else -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.family_photo_load_failed),
                        color = Color.White.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.close), color = AccentColor)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = Color.White
                    )
                }
            }

            if (canRemove) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.family_remove_photo),
                        color = Color(0xFFFF8A80)
                    )
                }
            }
        }
    }
}

@Composable
private fun roleLabel(role: String): String {
    return when (role.lowercase()) {
        "owner" -> stringResource(R.string.family_role_owner)
        "admin" -> stringResource(R.string.family_role_admin)
        "editor" -> stringResource(R.string.family_role_editor)
        "viewer" -> stringResource(R.string.family_role_viewer)
        else -> role.ifBlank { stringResource(R.string.family_role_member) }
    }
}

private fun photoTitle(context: Context, photo: Backend.FamilyPhoto): String {
    val title = photo.title.trim()
    if (title.isNotEmpty() && !title.equals("null", ignoreCase = true)) return title
    val createdAt = photo.createdAt
    if (createdAt.length >= 16) {
        val time = createdAt.substring(5, 16).replace('T', ' ')
        return context.getString(R.string.family_photo_at, time)
    }
    return context.getString(R.string.family_photo)
}

@Composable
private fun familyTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    disabledTextColor = Color.White.copy(alpha = 0.5f),
    cursorColor = AccentColor,
    focusedBorderColor = AccentColor,
    unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
    disabledBorderColor = Color.White.copy(alpha = 0.15f),
    focusedLabelColor = AccentColor,
    unfocusedLabelColor = Color.White.copy(alpha = 0.6f),
    disabledLabelColor = Color.White.copy(alpha = 0.35f),
    focusedContainerColor = Color.White.copy(alpha = 0.05f),
    unfocusedContainerColor = Color.White.copy(alpha = 0.05f),
    disabledContainerColor = Color.White.copy(alpha = 0.03f)
)

/**
 * 家庭相册缩略图/大图下载：复用 ar-portrait 的登录态与自签证书信任，
 * 只把文件落到 cache/family，图片解码交给 Coil。
 */
private class FamilyImageRepo(
    context: Context,
    private val backend: Backend
) {
    private val dir = File(context.cacheDir, "family").apply { mkdirs() }
    private val gate = Semaphore(4)

    suspend fun thumb(photo: Backend.FamilyPhoto): File? =
        ensure(photo, "th_${photo.id}.jpg", 360)

    suspend fun full(photo: Backend.FamilyPhoto): File? =
        ensure(photo, "b_${photo.id}.jpg", 1600)

    private suspend fun ensure(
        photo: Backend.FamilyPhoto,
        fileName: String,
        width: Int
    ): File? = withContext(Dispatchers.IO) {
        val imageName = photo.imageName
        if (imageName.isNullOrBlank() || imageName.equals("null", ignoreCase = true)) {
            return@withContext null
        }
        val file = File(dir, fileName)
        if (file.exists() && file.length() > 0) return@withContext file
        gate.withPermit {
            if (file.exists() && file.length() > 0) return@withPermit file
            val path = if (imageName.startsWith("/")) {
                imageName
            } else {
                "/f/$imageName?w=$width"
            }
            val downloaded = backend.download(path, file)
            if (downloaded > 0 && file.length() > 0) {
                file
            } else {
                file.delete()
                null
            }
        }
    }
}