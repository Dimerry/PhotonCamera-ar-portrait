package com.hinnka.mycamera.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.dimerry.artrack.Backend
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AccountBackgroundColor = Color(0xFF151515)

/**
 * AR 后端账号页。
 *
 * 未登录时只展示服务器地址、用户名、密码三个登录字段；已登录时展示当前
 * 服务器和账号，并允许修改用户名、显示名、密码以及退出登录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArAccountScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backend = remember(context) { Backend(context) }

    var loggedIn by remember { mutableStateOf(backend.loggedIn()) }
    var host by rememberSaveable { mutableStateOf(backend.base().orEmpty()) }
    var loginUser by rememberSaveable { mutableStateOf(backend.user().orEmpty()) }
    var loginPassword by rememberSaveable { mutableStateOf("") }
    var loginRunning by remember { mutableStateOf(false) }

    var profileUser by remember { mutableStateOf(backend.user().orEmpty()) }
    var profileName by remember { mutableStateOf(backend.displayName()) }
    var profileSaving by remember { mutableStateOf(false) }

    var oldPassword by rememberSaveable { mutableStateOf("") }
    var newPassword by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var passwordSaving by remember { mutableStateOf(false) }

    var showLogoutConfirm by remember { mutableStateOf(false) }

    fun applyLoggedOutState() {
        loggedIn = false
        loginUser = ""
        loginPassword = ""
        profileUser = ""
        profileName = ""
        oldPassword = ""
        newPassword = ""
        confirmPassword = ""
        host = backend.base().orEmpty()
    }

    fun signIn() {
        if (loginRunning) return
        if (host.isBlank() || loginUser.isBlank() || loginPassword.isBlank()) {
            Toast.makeText(context, R.string.settings_ar_login_missing, Toast.LENGTH_SHORT).show()
            return
        }
        loginRunning = true
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                backend.login(host.trim(), loginUser.trim(), loginPassword)
            }
            loginRunning = false
            if (error != null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.settings_ar_login_failed, error),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                host = backend.base().orEmpty()
                loginUser = backend.user()
                loginPassword = ""
                profileUser = backend.user()
                profileName = backend.displayName()
                loggedIn = true
                Toast.makeText(
                    context,
                    context.getString(R.string.settings_ar_login_success, backend.user()),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun saveProfile() {
        if (profileSaving) return
        if (profileUser.isBlank()) {
            Toast.makeText(
                context,
                R.string.settings_ar_account_username_required,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        profileSaving = true
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                backend.updateProfile(profileUser, profileName)
            }
            profileSaving = false
            if (error != null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.settings_ar_account_save_failed, error),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                profileUser = backend.user()
                profileName = backend.displayName()
                loginUser = backend.user()
                Toast.makeText(
                    context,
                    R.string.settings_ar_account_save_success,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun changePassword() {
        if (passwordSaving) return
        if (oldPassword.isBlank() || newPassword.isBlank() || confirmPassword.isBlank()) {
            Toast.makeText(
                context,
                R.string.settings_ar_account_password_missing,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (newPassword != confirmPassword) {
            Toast.makeText(
                context,
                R.string.settings_ar_account_password_mismatch,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        passwordSaving = true
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                backend.changePassword(oldPassword, newPassword)
            }
            passwordSaving = false
            if (error != null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.settings_ar_account_password_failed, error),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                oldPassword = ""
                newPassword = ""
                confirmPassword = ""
                Toast.makeText(
                    context,
                    R.string.settings_ar_account_password_success,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AccountBackgroundColor)
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.settings_ar_account),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium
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
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            if (!loggedIn) {
                LoginForm(
                    host = host,
                    onHostChange = { host = it },
                    username = loginUser,
                    onUsernameChange = { loginUser = it },
                    password = loginPassword,
                    onPasswordChange = { loginPassword = it },
                    running = loginRunning,
                    onSignIn = ::signIn
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.settings_ar_account_signed_in,
                        profileName.ifBlank { profileUser }
                    ),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(16.dp))

                SettingsSection(title = stringResource(R.string.settings_ar_account)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_ar_account_server),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp
                        )
                        Text(
                            text = backend.base(),
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        AccountTextField(
                            value = profileUser,
                            onValueChange = { profileUser = it },
                            label = stringResource(R.string.settings_ar_account_username),
                            enabled = !profileSaving
                        )
                        AccountTextField(
                            value = profileName,
                            onValueChange = { profileName = it },
                            label = stringResource(R.string.settings_ar_account_display_name),
                            enabled = !profileSaving
                        )
                        Button(
                            onClick = ::saveProfile,
                            enabled = !profileSaving,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AccentColor,
                                contentColor = OnAccentColor
                            )
                        ) {
                            Text(
                                if (profileSaving) {
                                    stringResource(R.string.settings_ar_account_saving)
                                } else {
                                    stringResource(R.string.settings_ar_account_save)
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                SettingsSection(title = stringResource(R.string.settings_ar_account_password_section)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PasswordField(
                            value = oldPassword,
                            onValueChange = { oldPassword = it },
                            label = stringResource(R.string.settings_ar_account_old_password),
                            enabled = !passwordSaving
                        )
                        PasswordField(
                            value = newPassword,
                            onValueChange = { newPassword = it },
                            label = stringResource(R.string.settings_ar_account_new_password),
                            enabled = !passwordSaving
                        )
                        PasswordField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it },
                            label = stringResource(R.string.settings_ar_account_confirm_password),
                            enabled = !passwordSaving
                        )
                        Button(
                            onClick = ::changePassword,
                            enabled = !passwordSaving,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AccentColor,
                                contentColor = OnAccentColor
                            )
                        ) {
                            Text(
                                if (passwordSaving) {
                                    stringResource(R.string.settings_ar_account_saving)
                                } else {
                                    stringResource(R.string.settings_ar_account_password_section)
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = { showLogoutConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF7A2A2A),
                        contentColor = Color.White
                    )
                ) {
                    Text(stringResource(R.string.settings_ar_account_logout))
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            title = { Text(stringResource(R.string.settings_ar_account_logout_title)) },
            text = { Text(stringResource(R.string.settings_ar_account_logout_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutConfirm = false
                        backend.logout()
                        applyLoggedOutState()
                        Toast.makeText(
                            context,
                            R.string.settings_ar_account_logout_success,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                ) {
                    Text(stringResource(R.string.settings_ar_account_logout))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) {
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
private fun LoginForm(
    host: String,
    onHostChange: (String) -> Unit,
    username: String,
    onUsernameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    running: Boolean,
    onSignIn: () -> Unit
) {
    SettingsSection(title = stringResource(R.string.settings_ar_login_title)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AccountTextField(
                value = host,
                onValueChange = onHostChange,
                label = stringResource(R.string.settings_ar_login_host),
                enabled = !running,
                keyboardType = KeyboardType.Uri
            )
            AccountTextField(
                value = username,
                onValueChange = onUsernameChange,
                label = stringResource(R.string.settings_ar_login_user),
                enabled = !running
            )
            PasswordField(
                value = password,
                onValueChange = onPasswordChange,
                label = stringResource(R.string.settings_ar_login_password),
                enabled = !running
            )
            Button(
                onClick = onSignIn,
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccentColor,
                    contentColor = OnAccentColor
                )
            ) {
                Text(
                    if (running) {
                        stringResource(R.string.settings_ar_login_running)
                    } else {
                        stringResource(R.string.settings_ar_login_title)
                    }
                )
            }
        }
    }
}

@Composable
private fun AccountTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = accountTextFieldColors()
    )
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = accountTextFieldColors()
    )
}

@Composable
private fun accountTextFieldColors() = OutlinedTextFieldDefaults.colors(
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