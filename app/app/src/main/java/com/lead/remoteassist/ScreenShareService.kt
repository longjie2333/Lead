package com.lead.remoteassist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.CandidatePairChangeEvent
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.roundToInt

class ScreenShareService : Service() {
    @Volatile private var sid = ""
    @Volatile private var captureActive = false
    internal val acceptsControl: Boolean get() = captureActive && Lead.share === this && sid == Lead.id

    internal fun invalidateCapture() {
        captureActive = false
        releaseSafely("disable video track") { videoTrack?.setEnabled(false) }
        releaseSafely("stop relay writes") { relaySink?.close() }
    }
    private var relaySink: RelaySink? = null
    private var directSelected = false
    private var jpeg = false
    private var answered = false
    private val pendingIce = mutableListOf<IceCandidate>()
    private var bridge: mobile.Service? = null
    private val peers = mutableMapOf<String, PeerConnection>()
    private val senders = mutableMapOf<String, RtpSender>()
    private val controlChannels = mutableMapOf<String, DataChannel>()
    private val iceServers = mutableListOf<PeerConnection.IceServer>()
    private var qualityProfile = QualityProfile.BALANCED
    private val controlLedger = ControlLedger()
    private val controlContexts = linkedMapOf<String, Long>()

    private fun issueControlContext() {
        if (!acceptsControl || !Lead.allowed || Lead.reconnecting) return
        val context = java.util.UUID.randomUUID().toString()
        controlContexts[context] = System.nanoTime() / 1_000_000 + 1000
        if (controlContexts.size > 8) controlContexts.remove(controlContexts.keys.first())
        sendJson(JSONObject().put("type", "control-context").put("contextId", context)
            .put("phoneTimeMs", System.nanoTime() / 1_000_000.0).put("controlEpoch", Lead.controlEpoch))
    }

    private var eglBase: EglBase? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var captureWidth = 720
    private var captureHeight = 1280
    private var geometryId = java.util.UUID.randomUUID().toString()
    private var geometrySinceUs = System.nanoTime() / 1000
    private var displayWidth = 0
    private var displayHeight = 0
    private var displayRotation = -1

    @Suppress("DEPRECATION")
    private fun rotation() = getSystemService(WindowManager::class.java).defaultDisplay.rotation

    private fun updateGeometry(metrics: DisplayMetrics) {
        val nextRotation = rotation()
        if (displayWidth == metrics.widthPixels && displayHeight == metrics.heightPixels && displayRotation == nextRotation) return
        displayWidth = metrics.widthPixels
        displayHeight = metrics.heightPixels
        displayRotation = nextRotation
        geometryId = java.util.UUID.randomUUID().toString()
        geometrySinceUs = System.nanoTime() / 1000
        controlContexts.clear()
        RemoteControlAccessibilityService.clearPending()
    }
    private var videoStats: VideoStats? = null

    private inner class VideoStats : Runnable {
        private val started = SystemClock.elapsedRealtime()
        private val uid = Process.myUid()
        private val startTx = TrafficStats.getUidTxBytes(uid)
        private val startRx = TrafficStats.getUidRxBytes(uid)
        private val startFrames = screenCapturer!!.numCapturedFrames
        var relayStarts = 0
        var peerRefreshes = 0

        private fun bytes(current: Long, start: Long): String =
            if (start < 0 || current < start) "unavailable" else (current - start).toString()

        override fun run() {
            if (videoStats !== this || sid.isEmpty() || Lead.share !== this@ScreenShareService) return
            if (Log.isLoggable(VIDEO_STATS_TAG, Log.DEBUG)) {
                val sample = "elapsedMs=${SystemClock.elapsedRealtime() - started}"
                val tx = bytes(TrafficStats.getUidTxBytes(uid), startTx)
                val rx = bytes(TrafficStats.getUidRxBytes(uid), startRx)
                val captured = screenCapturer!!.numCapturedFrames - startFrames
                Log.d(VIDEO_STATS_TAG, "$sample captured=$captured uidTxB=$tx uidRxB=$rx " +
                    "relayStarts=$relayStarts peerRefreshes=$peerRefreshes wss=${bridge?.videoStats(sid)}")
                relaySink?.logStats(sample)
                val viewer = sid
                peers[viewer]?.getStats { report ->
                    if (sid != viewer) return@getStats
                    for (stat in report.statsMap.values) {
                        if (stat.type == "outbound-rtp" && stat.members["kind"] == "video") {
                            val rtp = stat.members.filterKeys { it in RTP_FIELDS }
                            Log.d(VIDEO_STATS_TAG, "$sample rtp=$rtp")
                        }
                    }
                }
            }
            Lead.main.postDelayed(this, 10_000)
        }
    }

    private fun stopStats() {
        videoStats?.let { Lead.main.removeCallbacks(it) }
        videoStats = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SHARE) {
            Lead.stop()
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        sid = intent.getStringExtra("session") ?: ""
        bridge = Lead.core
        if (sid.isBlank() || sid != Lead.id || Lead.stage != Stage.CONSENT || bridge?.approve(sid) != true) {
            stopSelf()
            return START_NOT_STICKY
        }
        Lead.share = this
        captureActive = true
        Lead.stage = Stage.SHARING
        startForegroundCompat()
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching { startWebRtc(resultData) }.onFailure { Lead.status = "无法开始共享"; Lead.stop() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        invalidateCapture()
        stopStats()
        if (Lead.share === this) {
            Lead.share = null
            Lead.stop()
        }
        stopRelay()
        peers.keys.toList().forEach(::removePeer)
        val capturer = screenCapturer
        screenCapturer = null
        releaseSafely("stop capture") { capturer?.stopCapture() }
        releaseSafely("capture") { capturer?.dispose() }
        val track = videoTrack
        videoTrack = null
        releaseSafely("video track") { track?.dispose() }
        val source = videoSource
        videoSource = null
        releaseSafely("video source") { source?.dispose() }
        val helper = surfaceTextureHelper
        surfaceTextureHelper = null
        releaseSafely("capture surface") { helper?.dispose() }
        val factory = peerConnectionFactory
        peerConnectionFactory = null
        releaseSafely("peer factory") { factory?.dispose() }
        val egl = eglBase
        eglBase = null
        releaseSafely("EGL") { egl?.release() }
        Log.i(TAG, "Share cleanup completed")
        super.onDestroy()
    }

    private fun startWebRtc(resultData: Intent) {
        qualityProfile = QualityProfile.fromMode(Lead.quality)
        val metrics = currentDisplayMetrics()
        updateGeometry(metrics)
        val (width, height) = targetSize(metrics.widthPixels, metrics.heightPixels, qualityProfile.maxLongEdge)
        captureWidth = width
        captureHeight = height

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this)
                .setEnableInternalTracer(false)
                .createInitializationOptions(),
        )
        eglBase = EglBase.create()
        val encoderFactory = DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglBase!!.eglBaseContext)
        peerConnectionFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()

        surfaceTextureHelper = SurfaceTextureHelper.create("ScreenCaptureThread", eglBase!!.eglBaseContext)
        videoSource = peerConnectionFactory!!.createVideoSource(true)
        screenCapturer = ScreenCapturerAndroid(
            resultData,
            object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped")
                    invalidateCapture()
                    Lead.main.post {
                        if (Lead.share === this@ScreenShareService) Lead.stop()
                    }
                    stopSelf()
                }
            },
        )
        screenCapturer!!.initialize(surfaceTextureHelper, this, videoSource!!.capturerObserver)
        screenCapturer!!.startCapture(captureWidth, captureHeight, qualityProfile.frameRate)
        videoTrack = peerConnectionFactory!!.createVideoTrack(VIDEO_TRACK_ID, videoSource)

        updateIceServers(JSONArray(bridge!!.iceServers()))
        connectViewer()
    }

    internal fun pauseViewer() {
        stopStats()
        val previous = sid
        sid = ""
        removePeer(previous)
        directSelected = false
        RemoteControlAccessibilityService.clearPending()
        answered = false
        pendingIce.clear()
        stopRelay()
        updateNotification()
    }

    private fun stopRelay() {
        val sink = relaySink
        relaySink = null
        if (sink != null) {
            releaseSafely("detach relay") { videoTrack?.removeSink(sink) }
            releaseSafely("relay") { sink.close() }
        }
        jpeg = false
    }

    internal fun resumeViewer(session: String) {
        sid = session
        updateNotification()
        connectViewer()
    }

    private fun connectViewer() {
        if (Log.isLoggable(VIDEO_STATS_TAG, Log.DEBUG)) {
            val stats = VideoStats()
            videoStats = stats
            Lead.main.post(stats)
        }
        info()
        if (!Lead.forceRelay) createPeerForViewer(sid)
    }

    private fun info() {
        sendJson(JSONObject().put("type","stream-info").put("width",captureWidth).put("height",captureHeight)
            .put("stateSynced", true)
            .put("forceRelay",Lead.forceRelay).put("qualityMode",qualityProfile.mode).put("controlEnabled",Lead.allowed)
            .put("controlEpoch", Lead.controlEpoch).put("geometryId", geometryId).put("geometrySinceUs", geometrySinceUs))
    }

    internal fun signal(data: JSONObject) {
        if (sid != Lead.id) return
        val viewerId = sid
        data.put("viewerId",sid)
        when (data.optString("type")) {
            "direct" -> if (peers.containsKey(sid)) {
                directSelected = true
                stopRelay()
                Lead.transport = "WebRTC 直连"
            }
            "relay-only" -> {
                directSelected = false
                removePeer(sid)
                pendingIce.clear()
            }
            "answer" -> peers[sid]?.setRemoteDescription(object : SdpObserver by loggingSdpObserver("answer") {
                override fun onSetSuccess() {
                    Lead.main.post {
                        if (viewerId != sid) return@post
                        answered = true
                        pendingIce.forEach { peers[sid]?.addIceCandidate(it) }
                        pendingIce.clear()
                    }
                }
            }, SessionDescription(SessionDescription.Type.ANSWER,data.getString("sdp")))
            "candidate" -> {
                val ice = IceCandidate(data.getString("sdpMid"),data.getInt("sdpMLineIndex"),data.getString("candidate"))
                if (answered) peers[sid]?.addIceCandidate(ice) else if (pendingIce.size < 128) pendingIce.add(ice)
            }
            "quality-mode" -> applyQualityProfile(QualityProfile.fromMode(data.optString("mode")))
            "control" -> handleRemoteControl(data,false)
            "control-context-request" -> issueControlContext()
            "input-reset" -> {
                controlContexts.clear()
                RemoteControlAccessibilityService.clearPending()
            }
            "control-permission-request" -> if (Lead.allowed) Lead.control(true) else Lead.asking = true
            "keyframe" -> relaySink?.requestKey()
            "jpeg" -> { jpeg = true; relaySink?.useJpeg() }
        }
    }

    internal fun relay() {
        if (directSelected) return
        if (relaySink != null) { relaySink?.requestKey(); return }
        val sink = RelaySink(eglBase!!.eglBaseContext, bridge!!, sid, surfaceTextureHelper!!)
        relaySink = sink
        sink.profile(qualityProfile.frameRate,qualityProfile.maxBitrateBps)
        if (jpeg) sink.useJpeg()
        videoTrack?.addSink(sink)
        videoStats?.let { it.relayStarts++ }
        surfaceTextureHelper?.forceFrame()
        Lead.transport = "WSS 中继"
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screenCapturer != null) applyQualityProfile(qualityProfile)
    }

    private fun handleRemoteControl(data: JSONObject, fromDataChannel: Boolean) {
        if (!acceptsControl || Lead.reconnecting) return
        val viewerId = data.optString("viewerId")
        val action = data.optString("action")
        val requestId = data.optLong("requestId")
        val requestEpoch = data.optString("controlEpoch")
        var record: ControlLedger.Record? = null
        fun done(result: ControlResult) {
            record?.result = result
            sendControlAck(viewerId, requestId, requestEpoch, action, result, fromDataChannel)
        }
        if (Lead.selfControlBlocked || !Lead.allowed || !RemoteControlAccessibilityService.isRunning()) return done(ControlResult.REJECTED)
        if (data.optString("controlEpoch") != Lead.controlEpoch) return done(ControlResult.REJECTED)
        val rawId = data.opt("requestId") as? Number ?: return done(ControlResult.REJECTED)
        if (rawId.toDouble() != requestId.toDouble()) return done(ControlResult.REJECTED)
        controlLedger.enter(sid + "/" + Lead.controlEpoch)
        val payloadText = data.toString()
        controlLedger.find(requestId)?.let { previous ->
            if (previous.payload != payloadText) return done(ControlResult.REJECTED)
            previous.result?.let { return done(it) }
            return
        }
        record = controlLedger.claim(requestId, payloadText) ?: return done(ControlResult.REJECTED)
        // The phone issues this lease before action creation. Its age conservatively
        // includes both network directions, main-thread posting and execution waiting.
        val expires = controlContexts[data.optString("contextId")] ?: return done(ControlResult.REJECTED)
        val contextId = data.optString("contextId")
        val issuedAt = expires - 1000
        val frameAge = data.optDouble("frameAgeMs")
        val frameTimeUs = data.optDouble("frameTimeUs")
        val relayEvidence = data.optString("videoMode") == "relay"
        val geometry = data.optString("geometryId")
        val validAtSubmission = {
            val now = System.nanoTime() / 1_000_000.0
            val sourceAge = if (relayEvidence) now - frameTimeUs / 1000 else frameAge + now - issuedAt
            val metrics = currentDisplayMetrics()
            acceptsControl && now < expires && sourceAge.isFinite() && sourceAge >= 0 && sourceAge < 2000 &&
                controlContexts[contextId] == expires && data.optString("videoMode") in setOf("direct", "relay") &&
                geometry == geometryId && now - sourceAge >= geometrySinceUs / 1000.0 &&
                metrics.widthPixels == displayWidth && metrics.heightPixels == displayHeight && rotation() == displayRotation
        }
        if (!validAtSubmission()) return done(ControlResult.REJECTED)
        val defaultDuration = when (action) { "longPress" -> 650L; "multiSwipe" -> 180L; else -> 120L }
        val duration = if (data.has("durationMs")) (data.opt("durationMs") as? Number)?.toDouble() else defaultDuration.toDouble()
        val minimumDuration = when (action) { "longPress" -> 550; "swipe", "multiSwipe" -> 60; else -> 1 }
        if (duration == null || !duration.isFinite() || duration % 1.0 != 0.0 || duration < minimumDuration || duration > 2000) return done(ControlResult.REJECTED)
        val durationMs = duration.toLong()
        if (action == "multiSwipe") {
            val pointers = data.optJSONArray("pointers") ?: return done(ControlResult.REJECTED)
            if (pointers.length() !in 1..5) return done(ControlResult.REJECTED)
            val strokes = mutableListOf<RemoteControlAccessibilityService.PointerStroke>()
            for (index in 0 until pointers.length()) {
                val pointer = pointers.optJSONObject(index) ?: return done(ControlResult.REJECTED)
                strokes += RemoteControlAccessibilityService.PointerStroke(
                    startX = coordinate(pointer, "startX") ?: return done(ControlResult.REJECTED),
                    startY = coordinate(pointer, "startY") ?: return done(ControlResult.REJECTED),
                    endX = coordinate(pointer, "endX") ?: return done(ControlResult.REJECTED),
                    endY = coordinate(pointer, "endY") ?: return done(ControlResult.REJECTED),
                )
            }
            RemoteControlAccessibilityService.performMultiSwipe(strokes, durationMs, validAtSubmission, ::done)
            return
        }

        val payload = mutableMapOf<String, Double>()
        val keys = when (action) {
            "tap", "longPress" -> listOf("x", "y")
            "swipe" -> listOf("startX", "startY", "endX", "endY")
            "back", "home", "recents" -> emptyList()
            else -> return done(ControlResult.REJECTED)
        }
        for (key in keys) {
            payload[key] = coordinate(data, key) ?: return done(ControlResult.REJECTED)
        }

        RemoteControlAccessibilityService.perform(action, payload, durationMs, validAtSubmission, ::done)
    }

    private fun coordinate(data: JSONObject, key: String): Double? =
        (data.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..1.0 }

    private fun sendControlAck(viewerId: String, requestId: Long, epoch: String, action: String, result: ControlResult, preferDataChannel: Boolean) {
        if (viewerId != sid || viewerId != Lead.id || Lead.reconnecting) return
        val message = when {
            result == ControlResult.COMPLETED -> "ok"
            result == ControlResult.UNKNOWN -> "系统执行结果未知，请在手机重新授权"
            epoch.isEmpty() -> "控制协议已更新，请刷新页面"
            !Lead.allowed -> "控制未授权"
            Lead.selfControlBlocked -> "手机已禁止远程操作 Lead"
            !RemoteControlAccessibilityService.isRunning() -> "无障碍服务未开启"
            else -> "操作被取消或未执行"
        }
        val ack = JSONObject()
            .put("type", "control-ack")
            .put("requestId", requestId)
            .put("controlEpoch", epoch)
            .put("action", action)
            .put("ok", result == ControlResult.COMPLETED)
            .put("result", result.name.lowercase())
            .put("message", message)
        if (preferDataChannel && sendDataChannel(viewerId, ack)) return
        sendJson(ack, viewerId)
    }

    private fun createPeerForViewer(viewerId: String) {
        if (peers.containsKey(viewerId)) return
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            disableIPv6OnWifi = false
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }
        val peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                Log.i(TAG, "Peer local ICE ${candidateType(candidate.sdp)}")
                sendJson(
                    JSONObject()
                        .put("type", "candidate")
                        .put("candidate", candidate.sdp)
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex),
                    viewerId,
                )
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) Lead.main.post {
                    if (viewerId == sid && viewerId == Lead.id && peers.containsKey(viewerId)) {
                        if (relaySink == null) Lead.transport = "WebRTC 直连"
                        videoStats?.let { it.peerRefreshes++ }
                        surfaceTextureHelper?.forceFrame()
                    }
                }
            }

            override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent) {
                sendJson(
                    JSONObject()
                        .put("type", "route")
                        .put("localType", candidateType(event.local.sdp))
                        .put("remoteType", candidateType(event.remote.sdp)),
                    viewerId,
                )
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                Log.i(TAG, "Peer ICE gathering=$state")
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
            override fun onTrack(transceiver: RtpTransceiver) = Unit
        }) ?: return

        val track = videoTrack ?: return
        peers[viewerId] = peerConnection
        val sender = peerConnection.addTrack(track, listOf(STREAM_ID))
        senders[viewerId] = sender
        createControlChannel(viewerId, peerConnection)
        applySenderProfile(sender, qualityProfile)
        peerConnection.createOffer(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                if (viewerId != sid) return
                peerConnection.setLocalDescription(
                    object : SdpObserver {
                        override fun onSetSuccess() {
                            sendJson(
                                JSONObject()
                                    .put("type", "offer")
                                    .put("sdp", description.description),
                                viewerId,
                            )
                        }

                        override fun onSetFailure(error: String) {
                            Log.e(TAG, "Offer set failed for viewer: $error")
                        }

                        override fun onCreateSuccess(description: SessionDescription) = Unit
                        override fun onCreateFailure(error: String) = Unit
                    },
                    description,
                )
            }

            override fun onSetSuccess() = Unit
            override fun onCreateFailure(error: String) {
                Log.e(TAG, "Offer failed: $error")
            }

            override fun onSetFailure(error: String) {
                Log.e(TAG, "Offer set failed: $error")
            }
        }, MediaConstraints())
    }

    private fun removePeer(viewerId: String) {
        senders.remove(viewerId)
        val channel = controlChannels.remove(viewerId)
        releaseSafely("channel observer") { channel?.unregisterObserver() }
        releaseSafely("close channel") { channel?.close() }
        releaseSafely("dispose channel") { channel?.dispose() }
        val peer = peers.remove(viewerId)
        releaseSafely("peer") { peer?.dispose() }
    }

    private fun createControlChannel(viewerId: String, peerConnection: PeerConnection) {
        val channel = peerConnection.createDataChannel("control", DataChannel.Init().apply {
            ordered = true
        }) ?: return
        controlChannels[viewerId] = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                Log.i(TAG, "Control DataChannel state=${channel.state()}")
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary || buffer.data.remaining() > 8192) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                runCatching {
                    val data = JSONObject(String(bytes, StandardCharsets.UTF_8)).put("viewerId", viewerId)
                    if (data.optString("type") == "control") Lead.main.post {
                        if (viewerId == sid && controlChannels[viewerId] === channel) runCatching { handleRemoteControl(data, true) }
                    }
                }.onFailure {
                    Log.w(TAG, "Invalid control message")
                }
            }
        })
    }

    private fun sendDataChannel(viewerId: String, data: JSONObject): Boolean {
        val channel = controlChannels[viewerId] ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        val bytes = data.toString().toByteArray(StandardCharsets.UTF_8)
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    private fun applyQualityProfile(profile: QualityProfile) {
        qualityProfile = profile
        val metrics = currentDisplayMetrics()
        updateGeometry(metrics)
        val (width, height) = targetSize(metrics.widthPixels, metrics.heightPixels, profile.maxLongEdge)
        captureWidth = width
        captureHeight = height
        runCatching {
            screenCapturer?.changeCaptureFormat(captureWidth, captureHeight, profile.frameRate)
        }.onFailure {
            Log.e(TAG, "Change capture format failed: ${it.message}", it)
        }
        senders.values.forEach { applySenderProfile(it, profile) }
        relaySink?.profile(profile.frameRate,profile.maxBitrateBps)
        info()
    }

    private fun applySenderProfile(sender: RtpSender, profile: QualityProfile) {
        val parameters = sender.parameters ?: return
        parameters.degradationPreference = profile.degradationPreference
        for (encoding in parameters.encodings) {
            encoding.maxBitrateBps = profile.maxBitrateBps
            encoding.minBitrateBps = profile.minBitrateBps
            encoding.maxFramerate = profile.frameRate
            encoding.scaleResolutionDownBy = 1.0
        }
        if (!sender.setParameters(parameters)) {
            Log.w(TAG, "Failed to apply RTP parameters for ${profile.mode}")
        }
    }

    private fun updateIceServers(servers: JSONArray) {
        iceServers.clear()
        for (index in 0 until servers.length()) {
            val server = servers.getJSONObject(index)
            val urls = server.get("urls")
            if (urls is JSONArray && urls.length() == 0) continue
            val builder = when (urls) {
                is JSONArray -> PeerConnection.IceServer.builder((0 until urls.length()).map { urls.getString(it) })
                else -> PeerConnection.IceServer.builder(urls.toString())
            }
            val username = server.optString("username", "")
            val credential = server.optString("credential", "")
            if (username.isNotBlank() || credential.isNotBlank()) {
                builder.setUsername(username).setPassword(credential)
            }
            iceServers.add(builder.createIceServer())
        }
    }

    private fun sendJson(data: JSONObject, viewerId: String = sid) {
        if (viewerId == Lead.id) bridge?.sendSignal(viewerId, data.toString())
    }

    private fun candidateType(candidate: String): String {
        val parts = candidate.split(" ")
        val typeIndex = parts.indexOf("typ")
        return if (typeIndex >= 0 && typeIndex + 1 < parts.size) parts[typeIndex + 1] else "--"
    }

    private fun loggingSdpObserver(operation: String): SdpObserver = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() {
            Log.i(TAG, "$operation succeeded")
        }

        override fun onCreateFailure(error: String) {
            Log.e(TAG, "$operation create failed: $error")
        }

        override fun onSetFailure(error: String) {
            Log.e(TAG, "$operation set failed: $error")
        }
    }

    private fun currentDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
            metrics.widthPixels = bounds.width()
            metrics.heightPixels = bounds.height()
            metrics.densityDpi = resources.displayMetrics.densityDpi
        } else {
            @Suppress("DEPRECATION")
            getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
        }
        return metrics
    }

    private fun even(value: Int): Int = if (value % 2 == 0) value else value - 1

    private fun targetSize(sourceWidth: Int, sourceHeight: Int, maxLongEdge: Int): Pair<Int, Int> {
        val longEdge = max(sourceWidth, sourceHeight)
        val scale = minOf(1f, maxLongEdge.toFloat() / longEdge.toFloat())
        return even(max(2, (sourceWidth * scale).roundToInt())) to
            even(max(2, (sourceHeight * scale).roundToInt()))
    }

    private fun shareNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, ScreenShareService::class.java).setAction(ACTION_STOP_SHARE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("远程协助")
            .setContentText(if (Lead.reconnecting) "等待对方重连，15 分钟后超时" else "正在共享屏幕")
            .setContentIntent(PendingIntent.getActivity(this,0,Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE))
            .setSmallIcon(android.R.drawable.presence_video_online)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_close_clear_cancel),"停止共享",stopIntent).build())
            .setOngoing(true)
            .build()
    }

    private fun updateNotification() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, shareNotification())
    }

    private fun startForegroundCompat() {
        val notification = shareNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Screen Share", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private data class QualityProfile(
        val mode: String,
        val maxLongEdge: Int,
        val frameRate: Int,
        val minBitrateBps: Int,
        val maxBitrateBps: Int,
        val degradationPreference: org.webrtc.RtpParameters.DegradationPreference,
    ) {
        companion object {
            val QUALITY = QualityProfile(
                mode = "quality",
                maxLongEdge = 1600,
                frameRate = 30,
                minBitrateBps = 1_200_000,
                maxBitrateBps = 3_000_000,
                degradationPreference = org.webrtc.RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION,
            )
            val BALANCED = QualityProfile(
                mode = "balanced",
                maxLongEdge = 1280,
                frameRate = 24,
                minBitrateBps = 800_000,
                maxBitrateBps = 2_000_000,
                degradationPreference = org.webrtc.RtpParameters.DegradationPreference.BALANCED,
            )
            val SPEED = QualityProfile(
                mode = "speed",
                maxLongEdge = 960,
                frameRate = 15,
                minBitrateBps = 300_000,
                maxBitrateBps = 900_000,
                degradationPreference = org.webrtc.RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE,
            )

            fun fromMode(mode: String): QualityProfile = when (mode) {
                "quality" -> QUALITY
                "speed" -> SPEED
                else -> BALANCED
            }
        }
    }

    companion object {
        private val RTP_FIELDS = setOf(
            "ssrc", "codecId", "framesEncoded", "keyFramesEncoded", "framesSent", "packetsSent",
            "bytesSent", "headerBytesSent", "retransmittedBytesSent",
        )
        private const val TAG = "ScreenShareService"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val ACTION_STOP_SHARE = "com.lead.remoteassist.STOP_SHARE"
        private const val CHANNEL_ID = "screen_share"
        private const val NOTIFICATION_ID = 1001
        private const val STREAM_ID = "screen-stream"
        private const val VIDEO_TRACK_ID = "screen-video"
    }
}
