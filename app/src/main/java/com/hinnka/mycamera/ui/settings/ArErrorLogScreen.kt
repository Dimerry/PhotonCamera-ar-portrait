package com.hinnka.mycamera.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dimerry.artrack.CrashLog
import com.dimerry.artrack.Trace
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.viewmodel.CameraViewModel

/**
 * AR 相册错误日志页。
 *
 * 与设置体系共用背景图；日志支持长按选择和一键复制，避免旧弹窗无法复制的问题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArErrorLogScreen(
    viewModel: CameraViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var log by remember { mutableStateOf(readArErrorLog(context)) }
    var showClearConfirm by remember { mutableStateOf(false) }

    fun copyLog() {
        if (log.isEmpty()) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) return
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                context.getString(R.string.settings_ar_error_log),
                log
            )
        )
        Toast.makeText(
            context,
            R.string.settings_ar_error_log_copied,
            Toast.LENGTH_SHORT
        ).show()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .settingsBackground(viewModel)
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.settings_ar_error_log),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.autoRotate()) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = Color.White
                    )
                }
            },
            actions = {
                TextButton(
                    enabled = log.isNotEmpty(),
                    onClick = ::copyLog
                ) {
                    Text(
                        text = stringResource(R.string.settings_ar_error_log_copy),
                        color = if (log.isNotEmpty()) {
                            AccentColor
                        } else {
                            Color.White.copy(alpha = 0.35f)
                        }
                    )
                }
                TextButton(
                    enabled = log.isNotEmpty(),
                    onClick = { showClearConfirm = true }
                ) {
                    Text(
                        text = stringResource(R.string.settings_ar_clear_log),
                        color = if (log.isNotEmpty()) {
                            Color(0xFFFF8A80)
                        } else {
                            Color.White.copy(alpha = 0.35f)
                        }
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
        )

        if (log.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.settings_ar_no_log),
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 14.sp
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                ) {
                    SelectionContainer {
                        Text(
                            text = log,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.settings_ar_error_log_clear_title)) },
            text = { Text(stringResource(R.string.settings_ar_error_log_clear_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        CrashLog.clear(context)
                        Trace.clear(context)
                        log = readArErrorLog(context)
                        Toast.makeText(
                            context,
                            R.string.settings_ar_error_log_cleared,
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFFF8A80))
                ) {
                    Text(stringResource(R.string.settings_ar_clear_log))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = Color(0xFF2D2D2D),
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }
}

private fun readArErrorLog(context: Context): String = buildString {
    append(CrashLog.read(context).orEmpty())
    append('\n')
    append(Trace.read(context).orEmpty())
}.trim()