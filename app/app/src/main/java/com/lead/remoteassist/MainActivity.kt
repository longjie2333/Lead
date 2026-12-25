package com.lead.remoteassist

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import mobile.Mobile
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        getSharedPreferences("lead_auth", 0).edit { clear() }
        if (Lead.config == null) Lead.config = runCatching { SettingsData.load(this) }.getOrNull()
        val prefs = getSharedPreferences("lead", 0)
        Lead.quality = prefs.getString("quality", "balanced") ?: "balanced"
        Lead.forceRelay = prefs.getBoolean("relay", false)
        val app = applicationContext
        val manager = getSystemService(MediaProjectionManager::class.java)
        setContent {
            var settings by rememberSaveable { mutableStateOf(false) }
            var pending by rememberSaveable { mutableStateOf("") }
            if (Lead.stage == Stage.SHARING) {
                DisposableEffect(window) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    onDispose { window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                }

                // Returning from Settings or rotating must not reopen it for the same session.
                var openedSettings by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(Lead.asking, Lead.reconnecting) {
                    if (Lead.asking && !Lead.reconnecting && !openedSettings && !accessibilityEnabled() &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    ) {
                        openedSettings = true
                        openAccessibility()
                    }
                }
            }
            val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (pending == Lead.id && Lead.stage == Stage.CONSENT) {
                    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                        val intent = Intent(app, ScreenShareService::class.java)
                            .putExtra("session", pending)
                            .putExtra(ScreenShareService.EXTRA_RESULT_DATA, result.data)
                        runCatching { ContextCompat.startForegroundService(app, intent) }
                            .onFailure { Lead.stop() }
                    } else {
                        Lead.stop()
                    }
                }
                pending = ""
            }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null && Lead.stage == Stage.IDLE) {
                    Lead.importing = true
                    thread {
                        var failure = "无法读取配置，请选择不超过 16384 个字符的 JSON 文件"
                        val data = runCatching {
                            val raw = app.contentResolver.openInputStream(uri)!!.bufferedReader().use { reader ->
                                val buffer = CharArray(16385)
                                var count = 0
                                while (count < buffer.size) {
                                    val read = reader.read(buffer, count, buffer.size - count)
                                    if (read < 0) break
                                    count += read
                                }
                                require(count < buffer.size)
                                String(buffer, 0, count)
                            }
                            failure = "配置格式无效，请检查 JSON 文件"
                            val imported = SettingsData(raw)
                            try {
                                Mobile.probe(raw)
                            } catch (exception: Exception) {
                                failure = exception.message ?: "隧道验证失败"
                                throw exception
                            }
                            failure = "无法安全保存配置，请检查设备存储和密钥库"
                            imported.save(app)
                            imported
                        }
                        Lead.main.post {
                            Lead.importing = false
                            data.onSuccess {
                                Lead.config = it
                                settings = false
                            }.onFailure { Lead.status = failure }
                        }
                    }
                }
            }
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            LeadScreen(
                settings = settings,
                onSettingsChange = { settings = it },
                onImport = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                onStart = {
                    if (Build.VERSION.SDK_INT >= 33) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    Lead.start()
                },
                onShareScreen = {
                    pending = Lead.id
                    Lead.stage = Stage.CONSENT
                    val intent = if (Build.VERSION.SDK_INT >= 34) {
                        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    } else {
                        manager.createScreenCaptureIntent()
                    }
                    projection.launch(intent)
                },
                accessibilityEnabled = RemoteControlAccessibilityService.isRunning(),
                onOpenAccessibility = ::openAccessibility,
                onCopy = ::copyLink,
                onShare = ::shareLink,
                onQualityChange = { quality ->
                    Lead.quality = quality
                    prefs.edit { putString("quality", quality) }
                },
                onRelayChange = { enabled ->
                    Lead.forceRelay = enabled
                    prefs.edit { putBoolean("relay", enabled) }
                },
                onBlockSelfControlChange = { enabled ->
                    val config = Lead.config
                    if (config != null && !Lead.importing) {
                        runCatching { config.withBlockSelfControl(enabled).also { it.save(app) } }
                            .onSuccess {
                                Lead.config = it
                                if (Lead.selfControlBlocked) RemoteControlAccessibilityService.clearPending()
                            }
                            .onFailure { Lead.status = "保存设置失败" }
                    }
                },
                onReset = { config ->
                    Lead.stop()
                    runCatching { SettingsData(config.raw).also { it.save(app) } }
                        .onSuccess { Lead.config = it }
                        .onFailure { Lead.status = "重置失败" }
                },
            )
        }
    }

    // An already enabled service may still be binding. It needs explicit session consent.
    private fun accessibilityEnabled(): Boolean {
        if (RemoteControlAccessibilityService.isRunning()) return true
        val service = ComponentName(this, RemoteControlAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
    }

    private fun openAccessibility() {
        Lead.enablingForRequest = Lead.asking && !Lead.reconnecting && !accessibilityEnabled()
        if (Lead.enablingForRequest) {
            Toast.makeText(this, "开启 Lead 无障碍服务即允许对方本次控制", Toast.LENGTH_LONG).show()
        }
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure {
                Lead.enablingForRequest = false
                Lead.status = "请在系统设置的无障碍服务中打开 Lead Remote Assist"
            }
    }

    private fun copyLink(link: String) {
        val clip = ClipData.newPlainText("Lead", link)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(this, "已复制邀请链接", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareLink(link: String) {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        startActivity(Intent.createChooser(intent, null))
    }

    override fun onStart() {
        super.onStart()
        Lead.inApp = true
        if (Lead.selfControlBlocked) RemoteControlAccessibilityService.clearPending()
    }

    override fun onResume() {
        super.onResume()
        if (Lead.enablingForRequest && !accessibilityEnabled()) Lead.enablingForRequest = false
        if (Lead.allowed && !RemoteControlAccessibilityService.isRunning()) Lead.control(false)
    }

    override fun onStop() {
        super.onStop()
        Lead.inApp = isChangingConfigurations
        if (!isChangingConfigurations && Lead.stage !in setOf(Stage.SHARING, Stage.CONSENT, Stage.IDLE)) Lead.stop()
    }
}
