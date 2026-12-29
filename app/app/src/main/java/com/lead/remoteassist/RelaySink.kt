package com.lead.remoteassist

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import org.webrtc.VideoSink
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal const val VIDEO_STATS_TAG = "LeadVideo"

/** Attach only during fallback. At most one retained texture crosses onto this thread. */
internal class RelaySink(private val shared: EglBase.Context,
                         private val session: String, private val capture: SurfaceTextureHelper,
                         private val jpegTransport: String = "JPEG 中继",
                         private val sendFrame: (ByteArray) -> Boolean) : VideoSink {
    private val thread = HandlerThread("LeadEncoder").apply { start() }
    private val worker = Handler(thread.looper)
    private val busy = AtomicBoolean()
    private val info = MediaCodec.BufferInfo()
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var egl: EglBase? = null
    private var drawer: VideoFrameDrawer? = null
    private var gl: GlRectDrawer? = null
    private var width = 0
    private var height = 0
    private var headers = byteArrayOf()
    private var sequence = 0
    private var syncing = true
    private var target = 2_000_000
    private var rate = target
    private var successes = 0
    private var retryKey = true
    @Volatile private var jpeg = false
    @Volatile private var closed = false
    @Volatile private var fps = 24
    @Volatile private var limit = 24
    @Volatile private var lastNs = 0L
    // Only the skipped-frame counter is updated outside the encoder thread.
    private val limited = AtomicLong()
    private var submitted = 0L
    private var encoded = 0L
    private var pendingOutputs = 0
    private var pollDelayMs = 6L
    private var lastSubmitNs = 0L
    private var keys = 0L
    private var keyBytes = 0L
    private var deltaBytes = 0L
    private var jpegFrames = 0L
    private var jpegBytes = 0L
    private var syncRequests = 0L
    private var syncSkipped = 0L
    private var refreshes = 0L
    private var pushFailed = 0L
    private val refresh = Runnable {
        if (!closed && session == Lead.id) {
            refreshes++
            capture.forceFrame()
        }
    }

    fun logStats(sample: String) = worker.post {
        if (!closed) {
            Log.d(VIDEO_STATS_TAG, "$sample relay submitted=$submitted encoded=$encoded keys=$keys " +
                "keyB=$keyBytes deltaB=$deltaBytes jpeg=$jpegFrames jpegB=$jpegBytes " +
                "limited=${limited.get()} refresh=$refreshes syncRequests=$syncRequests " +
                "syncSkipped=$syncSkipped pushFailed=$pushFailed")
        }
    }

    fun profile(frames: Int, bitrate: Int) = worker.post {
        limit = frames
        fps = if (jpeg) 8 else frames
        target = bitrate
        rate = bitrate
        releaseCodec()
    }
    fun requestKey() = worker.post { lastNs = 0L; retryKey = true; sync(); refresh.run() }
    fun useJpeg() = worker.post { fallback() }
    private fun fallback() {
        jpeg = true
        lastNs = 0L
        fps = 8
        releaseCodec()
        refresh.run()
        Lead.main.post { if (!closed && Lead.id == session) Lead.transport = jpegTransport }
    }
    private fun sync() {
        if (codec != null) syncRequests++
        syncing = true
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) }
    }
    override fun onFrame(frame: VideoFrame) {
        val now = System.nanoTime()
        if (closed) return
        val remaining = if (lastNs == 0L) 0L else 1_000_000_000L / fps - (now - lastNs)
        worker.removeCallbacks(refresh)
        if (remaining > 0 || !busy.compareAndSet(false,true)) {
            limited.incrementAndGet()
            // A static screen may never produce another frame after this update.
            worker.postDelayed(refresh, maxOf(1L, remaining / 1_000_000L + 1))
            return
        }
        lastNs = now
        frame.retain()
        if (!worker.post {
            try {
                if (!closed && session == Lead.id) {
                    if (jpeg) sendJpeg(frame) else encode(frame)
                }
            } catch (_: Exception) {
                if (!jpeg) fallback() else Lead.main.post {
                    if (!closed && session == Lead.id) {
                        Lead.status = "视频编码失败"
                        Lead.stop()
                    }
                }
            } finally { frame.release(); busy.set(false) }
        }) { frame.release(); busy.set(false) }
    }
    private fun create(w: Int,h: Int) {
        releaseCodec()
        width = w
        height = h
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,rate)
            setInteger(MediaFormat.KEY_FRAME_RATE,limit)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            if (android.os.Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = encoder
        encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = encoder.createInputSurface()
        val context = EglBase.create(shared,EglBase.CONFIG_RECORDABLE)
        egl = context
        context.createSurface(surface!!)
        context.makeCurrent()
        gl = GlRectDrawer()
        drawer = VideoFrameDrawer()
        encoder.start()
        sync()
    }
    private fun encode(frame: VideoFrame) {
        if (codec == null || width != frame.rotatedWidth || height != frame.rotatedHeight) create(frame.rotatedWidth,frame.rotatedHeight)
        drain()
        drawer!!.drawFrame(frame,gl!!,null,0,0,width,height)
        egl!!.swapBuffers(frame.timestampNs)
        submitted++
        pendingOutputs++
        lastSubmitNs = System.nanoTime()
        pollDelayMs = 6
        worker.removeCallbacks(poll)
        worker.postDelayed(poll,6)
    }
    private val poll = object : Runnable {
        override fun run() {
            if (closed || codec == null) return
            try {
                val before = encoded
                drain()
                if (pendingOutputs == 0) return
                if (System.nanoTime() - lastSubmitNs >= 2_000_000_000L) {
                    fallback()
                    return
                }
                pollDelayMs = if (encoded > before) 6 else minOf(200, pollDelayMs * 2)
                worker.postDelayed(this, pollDelayMs)
            } catch (_: Exception) { fallback() }
        }
    }
    private fun drain() {
        val encoder = codec ?: return
        while (true) {
            val index = encoder.dequeueOutputBuffer(info,0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = encoder.outputFormat
                headers = listOf("csd-0","csd-1").mapNotNull { format.getByteBuffer(it)?.duplicate() }
                    .fold(byteArrayOf()) { a,b -> a + ByteArray(b.remaining()).also { b.get(it) } }
                continue
            }
            if (index < 0) return
            try {
                if (info.size == 0) continue
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val data = ByteArray(info.size)
                encoder.getOutputBuffer(index)!!.get(data)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { headers = data; continue }
                pendingOutputs = maxOf(0, pendingOutputs - 1)
                encoded++
                if (key) {
                    keys++
                    keyBytes += headers.size + data.size
                } else {
                    deltaBytes += data.size
                    if (syncing) {
                        syncSkipped++
                        continue
                    }
                }
                if (send(1,key,info.presentationTimeUs,width,height,if (key) headers + data else data)) {
                    syncing = false
                    retryKey = true
                } else {
                    sync()
                    if (retryKey) {
                        retryKey = false
                        worker.removeCallbacks(refresh)
                        worker.postDelayed(refresh, 1000L / fps)
                    }
                }
            } finally { encoder.releaseOutputBuffer(index,false) }
        }
    }
    private fun sendJpeg(frame: VideoFrame) {
        val src = frame.buffer
        val ratio = minOf(1.0,960.0 / maxOf(src.width,src.height))
        val w = (src.width * ratio).toInt() and -2
        val h = (src.height * ratio).toInt() and -2
        val scaled = src.cropAndScale(0,0,src.width,src.height,w,h)
        val yuv = try { scaled.toI420() } finally { scaled.release() } ?: return
        val pixels = ByteArray(w*h*3/2)
        try {
            val y = yuv.dataY
            for (row in 0 until h) { y.position(row*yuv.strideY); y.get(pixels,row*w,w) }
            val u = yuv.dataU
            val v = yuv.dataV
            var offset = w*h
            for (row in 0 until h/2) for (col in 0 until w/2) {
                pixels[offset++] = v.get(row*yuv.strideV + col)
                pixels[offset++] = u.get(row*yuv.strideU + col)
            }
        } finally { yuv.release() }
        val out = ByteArrayOutputStream()
        if (YuvImage(pixels,ImageFormat.NV21,w,h,null).compressToJpeg(Rect(0,0,w,h),65,out)) {
            jpegFrames++
            jpegBytes += out.size()
            send(2,true,frame.timestampNs/1000,w,h,out.toByteArray())
        }
    }
    private fun send(kind: Int,key: Boolean,pts: Long,w: Int,h: Int,data: ByteArray): Boolean {
        if (closed || session != Lead.id) return false
        val packet = ByteBuffer.allocate(18+data.size).put(kind.toByte()).put(if (key) 1.toByte() else 0.toByte())
            .putInt(sequence++).putLong(pts).putShort(w.toShort()).putShort(h.toShort()).put(data)
        val sent = sendFrame(packet.array())
        if (!sent) pushFailed++
        if (!sent || ++successes >= fps*3) {
            successes = 0
            fps = if (sent) minOf(if (jpeg) 8 else limit,fps+1) else maxOf(3,fps*3/4)
            rate = if (sent) minOf(target,rate+100_000) else maxOf(300_000,rate*3/4)
            runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,rate) }) }
        }
        return sent
    }
    private fun releaseCodec() {
        worker.removeCallbacks(poll)
        val oldDrawer = drawer
        drawer = null
        releaseSafely("frame drawer") { oldDrawer?.release() }
        val oldGl = gl
        gl = null
        releaseSafely("GL drawer") { oldGl?.release() }
        val oldEgl = egl
        egl = null
        releaseSafely("encoder EGL") { oldEgl?.release() }
        val oldSurface = surface
        surface = null
        releaseSafely("encoder surface") { oldSurface?.release() }
        val encoder = codec
        codec = null
        releaseSafely("stop codec") { encoder?.stop() }
        releaseSafely("release codec") { encoder?.release() }
        headers = byteArrayOf()
        pendingOutputs = 0
    }
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        worker.removeCallbacks(refresh)
        worker.removeCallbacks(poll)
        if (!worker.post {
            try { releaseCodec() } finally {
                thread.quitSafely()
                Log.i(VIDEO_STATS_TAG, "Encoder cleanup completed")
            }
        }) Log.e(VIDEO_STATS_TAG, "Encoder cleanup could not be scheduled")
    }
}
