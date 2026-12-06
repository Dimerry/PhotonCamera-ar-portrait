package com.hinnka.mycamera.ui.settings

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.hinnka.mycamera.ui.components.rememberBackgroundPainter
import com.hinnka.mycamera.viewmodel.CameraViewModel

internal val SettingsBackgroundColor = Color(0xFF151515)
internal val SettingsBackgroundScrim = Color.Black.copy(alpha = 0.62f)

/**
 * 设置体系页面统一背景：设置里选中的背景图 + 暗色遮罩。
 * 设置、服务器与账号、家庭等子页必须使用同一个入口，避免各自写死底色。
 */
@Composable
internal fun Modifier.settingsBackground(viewModel: CameraViewModel): Modifier {
    val backgroundPainter = rememberBackgroundPainter(viewModel)
    return this
        .background(SettingsBackgroundColor)
        .paint(backgroundPainter, contentScale = ContentScale.Crop)
        .background(SettingsBackgroundScrim)
}