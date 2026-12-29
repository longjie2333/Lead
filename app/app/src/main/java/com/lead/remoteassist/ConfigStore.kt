package com.lead.remoteassist

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mobile.Mobile
import java.net.URI

internal object ConfigStore {
    private val scope = MainScope()
    private val writes = Mutex()
    private var importGeneration = 0
    var checking by mutableStateOf(false)
        private set
    var probing by mutableStateOf(false)
        private set
    var resetting by mutableStateOf(false)
        private set

    // Serialize only the read-modify-write step so a slow download never holds up local edits.
    private suspend fun save(
        app: Context,
        generation: Int = importGeneration,
        change: (SettingsData?) -> SettingsData?,
    ): Boolean = writes.withLock {
        if (generation != importGeneration) return@withLock false
        val current = Lead.config
        val next = withContext(Dispatchers.IO) {
            change(current)?.also { it.save(app) }
        } ?: return@withLock false
        Lead.config = next
        true
    }

    fun setBlockSelfControl(app: Context, enabled: Boolean) {
        if (Lead.importing) return
        scope.launch {
            runCatching {
                if (save(app) { it?.copy(blockOverride = enabled) }) Lead.applyBlockOverride(enabled)
            }.onFailure { Lead.status = "保存设置失败" }
        }
    }

    fun resetInvite(app: Context) {
        if (Lead.importing || resetting) return
        resetting = true
        Lead.stop()
        scope.launch {
            runCatching { save(app) { it?.resetInvite() } }
                .onFailure { Lead.status = "重置失败" }
            resetting = false
        }
    }

    fun importConfig(
        app: Context,
        onImported: () -> Unit,
        readError: String,
        source: URI? = null,
        read: () -> String,
    ) {
        if (Lead.stage != Stage.IDLE || Lead.importing || resetting || probing) return
        // Invalidate late responses even when re-importing the same URL.
        importGeneration++
        Lead.importing = true
        scope.launch {
            var failure = readError
            val result = runCatching {
                val imported = withContext(Dispatchers.IO) {
                    val raw = read()
                    failure = "配置格式无效，请检查 JSON 内容"
                    val settings = SettingsData(raw, source = source)
                    try {
                        Mobile.probe(raw)
                    } catch (exception: Exception) {
                        failure = exception.message ?: "隧道验证失败"
                        throw exception
                    }
                    settings
                }
                failure = "无法安全保存配置，请检查设备存储和密钥库"
                save(app) { imported }
            }
            Lead.importing = false
            result.onSuccess { onImported() }.onFailure { Lead.status = failure }
        }
    }

    fun checkForUpdates(app: Context, manual: Boolean = false) {
        val original = Lead.config ?: return
        val source = original.source ?: return
        if (checking || Lead.importing) return
        val generation = importGeneration
        checking = true
        scope.launch {
            var failure = "无法下载配置，请检查网络和配置链接"
            val message = runCatching {
                val raw = withContext(Dispatchers.IO) {
                    downloadConfig(source).takeUnless { sameConfig(original.raw, it) }
                } ?: return@runCatching "配置已是最新"

                // Probing binds the tunnel. Wait if the user started waiting during the download.
                snapshotFlow { Lead.stage == Stage.IDLE && !Lead.importing && !resetting }.first { it }
                if (generation != importGeneration) return@runCatching null
                // Main-thread ownership is acquired before suspending. start/import
                // share this boundary until probe and persistence have completed.
                probing = true
                try {
                    failure = "新配置验证失败，已保留当前配置"
                    val candidate = withContext(Dispatchers.IO) {
                        original.copy(raw = raw).also { Mobile.probe(raw) }
                    }
                    failure = "保存配置失败"
                    check(Lead.stage == Stage.IDLE)
                    val updated = save(app, generation) { latest ->
                        if (latest === original) candidate else latest?.copy(raw = raw)
                    }
                    if (updated) "配置已更新" else null
                } finally {
                    probing = false
                }
            }.getOrElse { failure }
            checking = false
            if (manual && message != null && generation == importGeneration) {
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
