package com.lead.remoteassist

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Keeps one projection and its output surface attached until capture stops. */
internal class ScreenCapture(private val permission: Intent, private val stopped: () -> Unit) : VideoSink {
    private lateinit var helper: SurfaceTextureHelper
    private lateinit var observer: CapturerObserver
    private lateinit var manager: MediaProjectionManager
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    @Volatile private var running = false
    @Volatile var numCapturedFrames = 0L
        private set

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            running = false
            stopped()
        }
    }

    fun initialize(helper: SurfaceTextureHelper, context: Context, observer: CapturerObserver) {
        this.helper = helper
        this.observer = observer
        manager = context.getSystemService(MediaProjectionManager::class.java)
    }

    fun startCapture(width: Int, height: Int) {
        check(!running)
        val current = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, permission))
        projection = current
        current.registerCallback(projectionCallback, helper.handler)
        helper.setTextureSize(width, height)
        val output = Surface(helper.surfaceTexture)
        surface = output
        display = current.createVirtualDisplay("LeadScreen", width, height, 400,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
            output, null, helper.handler)
        running = true
        observer.onCapturerStarted(true)
        helper.startListening(this)
    }

    fun changeCaptureFormat(width: Int, height: Int) {
        helper.handler.post {
            if (!running) return@post
            helper.setTextureSize(width, height)
            display?.resize(width, height, 400)
        }
    }

    override fun onFrame(frame: VideoFrame) {
        if (!running) return
        numCapturedFrames++
        observer.onFrameCaptured(frame)
    }

    fun halt() {
        running = false
    }

    fun stopCapture() {
        halt()
        if (!::helper.isInitialized) return
        releaseSafely("stop capture listener") { helper.stopListening() }
        val previousDisplay = display
        display = null
        releaseSafely("virtual display") { previousDisplay?.release() }
        val previousSurface = surface
        surface = null
        releaseSafely("projection surface") { previousSurface?.release() }
        val previousProjection = projection
        projection = null
        releaseSafely("projection callback") { previousProjection?.unregisterCallback(projectionCallback) }
        releaseSafely("projection") { previousProjection?.stop() }
        observer.onCapturerStopped()
    }
}
