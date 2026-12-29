package com.lead.remoteassist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

class RemoteControlAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
        if (Lead.enablingForRequest && Lead.asking) Lead.control(true)
    }

    override fun onDestroy() {
        if (instance === this) {
            mainHandler.removeCallbacks(timeout)
            active?.callback?.invoke(ControlResult.UNKNOWN)
            active = null
            Lead.control(false)
            instance = null
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private fun tapNormalized(x: Double, y: Double, durationMs: Long): Boolean {
        val (px, py) = toScreenPoint(x, y)
        val path = Path().apply { moveTo(px, py) }
        return dispatch(path, durationMs)
    }

    private fun swipeNormalized(
        startX: Double,
        startY: Double,
        endX: Double,
        endY: Double,
        durationMs: Long,
    ): Boolean {
        val (fromX, fromY) = toScreenPoint(startX, startY)
        val (toX, toY) = toScreenPoint(endX, endY)
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        return dispatch(path, durationMs)
    }

    private fun multiSwipeNormalized(strokes: List<PointerStroke>, durationMs: Long): Boolean {
        if (strokes.isEmpty() || strokes.size > 5) return false
        val builder = GestureDescription.Builder()
        val duration = durationMs
        for (stroke in strokes) {
            val (fromX, fromY) = toScreenPoint(stroke.startX, stroke.startY)
            val (toX, toY) = toScreenPoint(stroke.endX, stroke.endY)
            val path = Path().apply {
                moveTo(fromX, fromY)
                lineTo(toX, toY)
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
        }
        return dispatch(builder.build())
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatch(gesture)
    }

    private fun toScreenPoint(x: Double, y: Double): Pair<Float, Float> {
        val metrics = currentDisplayMetrics()
        require(x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0)
        val px = (x * (metrics.widthPixels - 1)).roundToInt()
        val py = (y * (metrics.heightPixels - 1)).roundToInt()
        return px.toFloat() to py.toFloat()
    }

    private fun currentDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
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

    // dispatchGesture cancels any gesture still in progress, even from this service.
    private class Command(
        val run: RemoteControlAccessibilityService.() -> Boolean,
        val callback: (ControlResult) -> Unit,
        val validAtSubmission: () -> Boolean,
        val session: String = Lead.id,
        val epoch: String = Lead.controlEpoch,
        val queuedAt: Long = android.os.SystemClock.uptimeMillis(),
    )

    private val pending = ArrayDeque<Command>()
    private var active: Command? = null
    private val timeout = Runnable {
        active?.callback?.invoke(ControlResult.UNKNOWN)
        // Keep the active command until Android supplies a terminal callback.
        // New authorization cannot bypass an operation whose outcome is unknown.
        Lead.control(false)
    }

    private fun enqueue(command: Command) {
        if (pending.size >= 4) return command.callback(ControlResult.REJECTED)
        pending.addLast(command)
        runNext()
    }

    private fun runNext() {
        if (active != null) return
        val command = pending.removeFirstOrNull() ?: return
        active = command
        val valid = instance === this && Lead.allowed && !Lead.selfControlBlocked && !Lead.reconnecting &&
            Lead.share?.acceptsControl == true &&
            command.session == Lead.id && command.epoch == Lead.controlEpoch &&
            android.os.SystemClock.uptimeMillis() - command.queuedAt < 600 && command.validAtSubmission()
        if (!valid || !runCatching { command.run(this) }.getOrDefault(false)) finish(command, ControlResult.REJECTED)
    }

    private fun finish(command: Command, result: ControlResult) {
        if (active !== command) return
        mainHandler.removeCallbacks(timeout)
        active = null
        command.callback(result)
        runNext()
    }

    private fun dispatch(gesture: GestureDescription): Boolean {
        val command = active ?: return false
        val listener = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = finish(command, ControlResult.COMPLETED)
            override fun onCancelled(gestureDescription: GestureDescription) = finish(command, ControlResult.CANCELLED)
        }
        if (!dispatchGesture(gesture, listener, mainHandler)) return false
        val duration = (0 until gesture.strokeCount).maxOf { gesture.getStroke(it).startTime + gesture.getStroke(it).duration }
        mainHandler.postDelayed(timeout, duration + 1000)
        return true
    }

    private fun global(action: Int): Boolean {
        val ok = performGlobalAction(action)
        finish(active!!, if (ok) ControlResult.COMPLETED else ControlResult.REJECTED)
        return true
    }

    companion object {
        private var instance by mutableStateOf<RemoteControlAccessibilityService?>(null)
        private val mainHandler = Handler(Looper.getMainLooper())

        fun isRunning(): Boolean = instance != null

        fun clearPending() {
            val queue = instance?.pending ?: return
            while (queue.isNotEmpty()) queue.removeFirst().callback(ControlResult.REJECTED)
        }

        internal fun perform(action: String, payload: Map<String, Double>, durationMs: Long, validAtSubmission: () -> Boolean, callback: (ControlResult) -> Unit) {
            val service = instance ?: return callback(ControlResult.REJECTED)
            service.enqueue(Command({
                when (action) {
                    "back" -> global(GLOBAL_ACTION_BACK)
                    "home" -> global(GLOBAL_ACTION_HOME)
                    "recents" -> global(GLOBAL_ACTION_RECENTS)
                    "tap", "longPress" -> tapNormalized(
                        payload.getValue("x"), payload.getValue("y"),
                        durationMs,
                    )
                    "swipe" -> swipeNormalized(
                        payload.getValue("startX"), payload.getValue("startY"),
                        payload.getValue("endX"), payload.getValue("endY"), durationMs,
                    )
                    else -> false
                }
            }, callback, validAtSubmission))
        }

        internal fun performMultiSwipe(strokes: List<PointerStroke>, durationMs: Long, validAtSubmission: () -> Boolean, callback: (ControlResult) -> Unit) {
            val service = instance ?: return callback(ControlResult.REJECTED)
            service.enqueue(Command({ multiSwipeNormalized(strokes, durationMs) }, callback, validAtSubmission))
        }
    }

    data class PointerStroke(
        val startX: Double,
        val startY: Double,
        val endX: Double,
        val endY: Double,
    )
}
