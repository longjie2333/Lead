package com.lead.remoteassist

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import mobile.Mobile
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.extra.SuperDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Folder
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Scan
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.concurrent.thread

class ConfigScanActivity : CaptureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
    }

    override fun initializeContent(): DecoratedBarcodeView = super.initializeContent().apply {
        ViewCompat.setOnApplyWindowInsetsListener(statusView) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            view.updatePadding(bottom = bottom + (16 * resources.displayMetrics.density).toInt())
            insets
        }
    }
}

private fun importConfig(app: Context, onImported: () -> Unit, readError: String, read: () -> String) {
    if (Lead.stage != Stage.IDLE || Lead.importing) return
    Lead.importing = true
    thread {
        var failure = readError
        val result = runCatching {
            val raw = read()
            failure = "配置格式无效，请检查 JSON 内容"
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
            result.onSuccess {
                Lead.config = it
                onImported()
            }.onFailure { Lead.status = failure }
        }
    }
}

@Composable
internal fun ConfigImportDialog(show: Boolean, onDismiss: () -> Unit, onImported: () -> Unit) {
    val app = LocalContext.current.applicationContext
    var link by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<SettingsData?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importConfig(app, onImported, "无法读取配置，请选择不超过 16384 个字符的 JSON 文件") {
                readConfig(requireNotNull(app.contentResolver.openInputStream(uri)))
            }
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.originalIntent?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
            Lead.status = "扫码导入需要相机权限，请在系统设置中允许 Lead 使用相机。"
        }
        val text = result.contents?.trim()?.removePrefix("\uFEFF") ?: return@rememberLauncherForActivityResult
        if (configUri(text) != null) {
            link = text
        } else {
            runCatching {
                val raw = if (text.startsWith(CONFIG_PREFIX)) decodeConfigLink(text) else text
                Mobile.validateConfig(raw)
                SettingsData(raw)
            }.onSuccess { scanned = it }
                .onFailure { Lead.status = "二维码中没有有效的 Lead 配置或配置链接" }
        }
    }

    SuperDialog(
        show = show,
        title = "导入配置",
        summary = if (Lead.config != null) "导入成功后，旧邀请链接将失效。" else null,
        onDismissRequest = onDismiss,
    ) {
        ImportOption(MiuixIcons.Folder, "从文件导入") {
            onDismiss()
            picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        ImportOption(MiuixIcons.Link, "从链接导入") {
            onDismiss()
            link = ""
        }
        ImportOption(MiuixIcons.Scan, "扫码导入") {
            onDismiss()
            scanner.launch(
                ScanOptions().setCaptureActivity(ConfigScanActivity::class.java)
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("将配置二维码放入框内")
                    .setBeepEnabled(false)
                    .setOrientationLocked(false)
                    .addExtra(Intents.Scan.CHARACTER_SET, "UTF-8")
                    .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, false),
            )
        }
        TextButton("取消", onDismiss, Modifier.fillMaxWidth().padding(top = 12.dp))
    }

    SuperDialog(show = link != null, title = "从链接导入", onDismissRequest = { link = null }) {
        val value = link.orEmpty().trim()
        val embedded = value.startsWith(CONFIG_PREFIX)
        val uri = if (embedded) null else configUri(value)
        val valid = embedded || uri != null
        val submit = {
            link = null
            if (embedded) {
                importConfig(app, onImported, "配置链接无效或内容过长") { decodeConfigLink(value) }
            } else if (uri != null) {
                importConfig(app, onImported, "无法下载配置，请检查网络和 JSON 直链") { downloadConfig(uri) }
            }
        }
        TextField(
            value = link.orEmpty(),
            onValueChange = { link = it },
            label = "粘贴配置链接",
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid) submit() }),
        )
        if (value.isNotEmpty() && !valid) {
            Text("请输入 HTTPS 配置直链或 lead://config/ 链接", color = MiuixTheme.colorScheme.error)
        }
        ImportButtons(valid, { link = null }, submit)
    }
    SuperDialog(
        show = scanned != null,
        title = "导入此配置？",
        summary = scanned?.link?.substringBefore("/#"),
        onDismissRequest = { scanned = null },
    ) {
        ImportButtons(true, { scanned = null }) {
            val config = scanned ?: return@ImportButtons
            scanned = null
            importConfig(app, onImported, "配置格式无效") { config.raw }
        }
    }
}

@Composable
private fun ImportOption(icon: ImageVector, title: String, onClick: () -> Unit) {
    BasicComponent(
        title = title,
        startAction = { Icon(icon, null, Modifier.padding(end = 14.dp), tint = MiuixTheme.colorScheme.primary) },
        onClick = onClick,
    )
}

@Composable
private fun ImportButtons(enabled: Boolean, cancel: () -> Unit, submit: () -> Unit) {
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton("取消", cancel, Modifier.weight(1f))
        TextButton("导入", submit, Modifier.weight(1f), enabled = enabled, colors = ButtonDefaults.textButtonColorsPrimary())
    }
}
