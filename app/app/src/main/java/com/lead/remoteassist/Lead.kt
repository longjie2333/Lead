package com.lead.remoteassist

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import mobile.Events
import mobile.Mobile
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class SettingsData(
    val raw: String,
    val invite: String = token(),
    val source: URI? = null,
    val blockOverride: Boolean? = null,
) {
    private val json = JSONObject(raw)
    val link = json.getString("origin") + "/#/r/" + invite
    // Keep the downloaded text intact for SHA-256 comparisons, even after local edits.
    private val blockDefault = (json.opt("blockSelfControl") ?: false) as Boolean
    val blockSelfControl = blockOverride ?: blockDefault

    fun resetInvite() = copy(invite = token())

    companion object {
        private const val ALIAS = "lead-invite-v1"
        private fun token() = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        private fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            return store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
        fun load(ctx: Context): SettingsData? {
            val value = ctx.getSharedPreferences("lead",0).getString("settings",null) ?: return null
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128, bytes,0,12))
            val obj = JSONObject(String(cipher.doFinal(bytes,12,bytes.size-12), Charsets.UTF_8))
            return SettingsData(
                raw = obj.getString("raw"),
                invite = obj.getString("invite"),
                source = obj.optString("source").takeIf { it.isNotEmpty() }?.let(::configUri),
                blockOverride = obj.opt("blockOverride") as? Boolean,
            )
        }
    }
    fun save(ctx: Context) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val bytes = JSONObject().put("raw", raw).put("invite", invite)
            .put("source", source?.toString()).put("blockOverride", blockOverride)
            .toString().toByteArray()
        val value = Base64.encodeToString(cipher.iv + cipher.doFinal(bytes),Base64.NO_WRAP)
        check(ctx.getSharedPreferences("lead",0).edit().putString("settings",value).commit())
    }
}

internal enum class Stage(val label: String) {
    IDLE("尚未开启"), CONNECTING("正在连接"), WAITING("等待协助"), REQUEST("收到协助请求"),
    CONSENT("正在授权"), SHARING("正在共享"), RETRY("连接失败，正在重试")
}

// Kotlin owns UI state on the main thread. Native events are tied to one run and one request.
internal object Lead {
    val main = Handler(Looper.getMainLooper())
    var config by mutableStateOf<SettingsData?>(null)
    // A run keeps the endpoint and defaults it started with, including while an update commits.
    private var sessionConfig by mutableStateOf<SettingsData?>(null)
    val currentConfig: SettingsData? get() = sessionConfig ?: config
    var inApp = false
    val selfControlBlocked: Boolean get() = inApp && currentConfig?.blockSelfControl == true
    var stage by mutableStateOf(Stage.IDLE)
    var allowed by mutableStateOf(false)
    var controlEpoch = java.util.UUID.randomUUID().toString()
        private set
    var asking by mutableStateOf(false)
    var enablingForRequest = false
    var reconnecting by mutableStateOf(false)
    var transport by mutableStateOf("")
    var status by mutableStateOf("")
    var quality by mutableStateOf("balanced")
    var forceRelay by mutableStateOf(false)
    var importing by mutableStateOf(false)
    var generation = 0
    @Volatile var id = ""
    @Volatile var core: mobile.Service? = null
    var share by mutableStateOf<ScreenShareService?>(null)
    fun applyBlockOverride(enabled: Boolean) {
        sessionConfig = sessionConfig?.copy(blockOverride = enabled)
        if (selfControlBlocked) RemoteControlAccessibilityService.clearPending()
    }
    fun start() {
        val settings = config ?: return
        if (stage != Stage.IDLE || share != null || importing || ConfigStore.resetting) return
        if (ConfigStore.probing) { status = "正在验证配置，请稍候"; return }
        val run = ++generation
        sessionConfig = settings
        stage = Stage.CONNECTING
        runCatching {
            core = Mobile.newService(settings.raw,settings.invite, Events { kind, sid, body ->
                main.post { if (run == generation) event(kind,sid,body) }
            })
            core!!.start()
        }.onFailure { stop(); status = "无法启动隧道" }
    }
    private fun event(kind: String, sid: String, body: String) {
        when(kind) {
            "ready" -> if (id.isEmpty()) stage = Stage.WAITING
            "retry" -> if (id.isEmpty()) stage = Stage.RETRY
            "paused" -> if (sid == id && stage == Stage.SHARING) {
                reconnecting = true
                transport = ""
                share?.pauseViewer()
            }
            "resumed" -> if (body == id && reconnecting) {
                id = sid
                reconnecting = false
                share?.resumeViewer(sid)
            }
            "request" -> { id = sid; stage = Stage.REQUEST }
            "closed" -> if (sid == id) {
                if (stage == Stage.SHARING) stop()
                else cancelRequest(sid)
            }
            "signal" -> if (sid == id && !reconnecting) runCatching { share?.signal(JSONObject(body)) }
            "media" -> if (sid == id && !reconnecting) share?.relay()
        }
    }
    fun cancelRequest(request: String) {
        if (request != id || stage !in setOf(Stage.REQUEST, Stage.CONSENT)) return
        core?.reject(request)
        id = ""
        stage = Stage.WAITING
    }
    fun control(enable: Boolean) {
        val next = enable && stage == Stage.SHARING && RemoteControlAccessibilityService.isRunning()
        if (next != allowed) controlEpoch = java.util.UUID.randomUUID().toString()
        allowed = next
        if (!allowed) RemoteControlAccessibilityService.clearPending()
        enablingForRequest = false
        asking = false
        core?.sendSignal(id,JSONObject().put("type","control-permission-status").put("enabled",allowed)
            .put("controlEpoch", controlEpoch).toString())
    }
    fun stop() {
        share?.invalidateCapture()
        generation++
        reconnecting = false
        enablingForRequest = false
        allowed = false
        controlEpoch = java.util.UUID.randomUUID().toString()
        asking = false
        id = ""
        RemoteControlAccessibilityService.clearPending()
        sessionConfig = null
        stage = Stage.IDLE
        transport = ""
        val previous = core
        core = null
        share?.stopSelf()
        releaseSafely("native service") { previous?.stop() }
    }
}
