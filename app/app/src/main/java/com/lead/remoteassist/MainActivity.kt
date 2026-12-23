package com.lead.remoteassist

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import mobile.Mobile
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.extra.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        getSharedPreferences("lead_auth",0).edit().clear().apply()
        if (Lead.config == null) Lead.config = runCatching { SettingsData.load(this) }.getOrNull()
        val prefs = getSharedPreferences("lead",0)
        Lead.quality = prefs.getString("quality","balanced") ?: "balanced"
        Lead.forceRelay = prefs.getBoolean("relay",false)
        val app = applicationContext
        val manager = getSystemService(MediaProjectionManager::class.java)
        setContent {
            var settings by remember { mutableStateOf(false) }
            var reset by remember { mutableStateOf(false) }
            var pending by rememberSaveable { mutableStateOf("") }
            val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (pending == Lead.id && Lead.stage == Stage.CONSENT) {
                    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                        val intent = Intent(app, ScreenShareService::class.java)
                            .putExtra("session",pending).putExtra(ScreenShareService.EXTRA_RESULT_DATA,result.data)
                        runCatching { ContextCompat.startForegroundService(app,intent) }.onFailure { Lead.stop() }
                    } else Lead.stop()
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
                                val buf = CharArray(16385)
                                var n = 0
                                while (n < buf.size) {
                                    val count = reader.read(buf,n,buf.size-n)
                                    if (count < 0) break
                                    n += count
                                }
                                require(n < buf.size)
                                String(buf,0,n)
                            }
                            failure = "配置格式无效，请检查 JSON 文件"
                            val imported = SettingsData(raw)
                            // Probe returns fixed user-facing messages. Never expose file or Keystore exceptions.
                            try {
                                Mobile.probe(raw)
                            } catch (e: Exception) {
                                failure = e.message ?: "隧道验证失败"
                                throw e
                            }
                            failure = "无法安全保存配置，请检查设备存储和密钥库"
                            imported.save(app)
                            imported
                        }
                        Lead.main.post {
                            Lead.importing = false
                            data.onSuccess { Lead.config = it; settings = false }
                                .onFailure { Lead.status = failure }
                        }
                    }
                }
            }
            LaunchedEffect(Lead.stage) { if (Lead.stage == Stage.REQUEST) settings = false }
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            val owner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MiuixTheme {
                    val cfg = Lead.config
                    val stage = Lead.stage
                    val idle = stage == Stage.IDLE
                    Scaffold(topBar = {
                        SmallTopAppBar(title = "Lead", actions = {
                            if (cfg != null) Button(onClick = { settings = !settings }) { Text(if (settings) "返回" else "设置") }
                            Spacer(Modifier.width(16.dp))
                        })
                    }) { padding ->
                        Column(Modifier.fillMaxSize().padding(padding).padding(24.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            if (settings || cfg == null) {
                                if (cfg != null) {
                                    Text(cfg.link.substringBefore("/#"),fontSize = 16.sp)
                                    Text(Lead.transport.ifEmpty { stage.label })
                                    val modes = mapOf("speed" to "流畅", "balanced" to "均衡", "quality" to "高清")
                                    Button(enabled = idle, onClick = {
                                        val keys = modes.keys.toList()
                                        Lead.quality = keys[(keys.indexOf(Lead.quality)+1)%keys.size]
                                        prefs.edit().putString("quality",Lead.quality).apply()
                                    }) { Text("默认画质 · "+modes[Lead.quality]) }
                                    Button(enabled = idle, onClick = {
                                        Lead.forceRelay = !Lead.forceRelay
                                        prefs.edit().putBoolean("relay",Lead.forceRelay).apply()
                                    }) { Text(if (Lead.forceRelay) "仅使用中继" else "优先直连") }
                                    Button(enabled = !Lead.importing, onClick = { reset = true }) { Text("重置邀请链接") }
                                }
                                Button(enabled = idle && !Lead.importing, onClick = { picker.launch(arrayOf("application/json","text/plain","application/octet-stream")) }) {
                                    Text(if (Lead.importing) "正在验证隧道" else "导入配置")
                                }
                            } else {
                                Text(Lead.transport.ifEmpty { stage.label }, fontSize = 23.sp)
                                if (stage == Stage.REQUEST) {
                                    Button(onClick = {
                                        pending = Lead.id
                                        Lead.stage = Stage.CONSENT
                                        projection.launch(if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
                                    },colors = ButtonDefaults.buttonColorsPrimary()) { Text("允许共享屏幕") }
                                    Button(onClick = { Lead.core?.reject(Lead.id) }) { Text("拒绝") }
                                }
                                if (stage == Stage.SHARING) {
                                    Text(if (Lead.allowed) "离开 Lead 后可操作其他应用" else "离开 Lead 后可共享其他应用")
                                    if (Lead.asking) Text("对方申请控制")
                                    Button(onClick = {
                                        if (Lead.allowed) Lead.control(false)
                                        else if (!RemoteControlAccessibilityService.isRunning()) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        else Lead.control(true)
                                    }) { Text(if (Lead.allowed) "撤销控制" else if (!RemoteControlAccessibilityService.isRunning()) "设置无障碍权限" else "允许本次控制") }
                                    if (Lead.asking) Button(onClick = { Lead.control(false) }) { Text("拒绝控制") }
                                }
                                if (idle) Button(enabled = !Lead.importing, onClick = {
                                    if (Build.VERSION.SDK_INT >= 33) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                    Lead.start()
                                }, minWidth = 204.dp,minHeight = 68.dp,colors = ButtonDefaults.buttonColorsPrimary()) { Text("开始等待") }
                                if (idle || stage == Stage.WAITING) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = {
                                        val clip = ClipData.newPlainText("Lead",cfg.link)
                                        if (Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true) }
                                        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                                    }) { Text("复制链接") }
                                    Button(onClick = { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,cfg.link),null)) }) { Text("分享链接") }
                                }
                            }
                            if (!idle) Button(onClick = { Lead.stop() },minWidth = 204.dp,colors = ButtonDefaults.buttonColorsPrimary()) {
                                Text(if (stage == Stage.SHARING) "停止协助" else "停止等待")
                            }
                        }
                    }
                    WindowDialog(show = reset,title = "重置邀请链接？",summary = "旧链接将失效，当前协助将结束。",onDismissRequest = { reset = false }) {
                        Button(onClick = {
                            Lead.stop()
                            runCatching { SettingsData(cfg!!.raw).also { it.save(app) } }.onSuccess { Lead.config = it }.onFailure { Lead.status = "重置失败" }
                            reset = false
                        }) { Text("重置") }
                    }
                    WindowDialog(show = Lead.status.isNotEmpty(),title = "Lead",summary = Lead.status,onDismissRequest = { Lead.status = "" }) {
                        Button(onClick = { Lead.status = "" }) { Text("确定") }
                    }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        Lead.inApp = true
        if (Lead.allowed && !RemoteControlAccessibilityService.isRunning()) Lead.control(false)
    }
    override fun onStop() {
        super.onStop()
        Lead.inApp = isChangingConfigurations
        if (!isChangingConfigurations && Lead.stage !in setOf(Stage.SHARING,Stage.CONSENT,Stage.IDLE)) Lead.stop()
    }
}
