package com.lead.remoteassist

import org.json.JSONObject

internal data class ControlInput(
    val action: String,
    val durationMs: Long,
    val payload: Map<String, Double> = emptyMap(),
    val strokes: List<RemoteControlAccessibilityService.PointerStroke> = emptyList(),
)

internal fun controlInput(data: JSONObject): ControlInput? {
    val action = data.optString("action")
    val defaultDuration = when (action) { "longPress" -> 650; "multiSwipe" -> 180; else -> 120 }
    val duration = if (data.has("durationMs")) (data.opt("durationMs") as? Number)?.toDouble() else defaultDuration.toDouble()
    val minimum = when (action) { "longPress" -> 550; "swipe", "multiSwipe" -> 60; else -> 1 }
    if (duration == null || !duration.isFinite() || duration % 1.0 != 0.0 || duration < minimum || duration > 2000) return null
    fun coordinates(source: JSONObject, keys: List<String>): Map<String, Double>? {
        val values = linkedMapOf<String, Double>()
        for (key in keys) {
            val value = (source.opt(key) as? Number)?.toDouble() ?: return null
            if (!value.isFinite() || value !in 0.0..1.0) return null
            values[key] = value
        }
        return values
    }
    val strokeKeys = listOf("startX", "startY", "endX", "endY")
    if (action == "multiSwipe") {
        val pointers = data.optJSONArray("pointers") ?: return null
        if (pointers.length() !in 1..5) return null
        val strokes = mutableListOf<RemoteControlAccessibilityService.PointerStroke>()
        for (index in 0 until pointers.length()) {
            val pointer = pointers.optJSONObject(index) ?: return null
            val values = coordinates(pointer, strokeKeys) ?: return null
            strokes += RemoteControlAccessibilityService.PointerStroke(values.getValue("startX"), values.getValue("startY"),
                values.getValue("endX"), values.getValue("endY"))
        }
        return ControlInput(action, duration.toLong(), strokes = strokes)
    }
    val keys = when (action) {
        "tap", "longPress" -> listOf("x", "y")
        "swipe" -> strokeKeys
        "back", "home", "recents" -> emptyList()
        else -> return null
    }
    return ControlInput(action, duration.toLong(), coordinates(data, keys) ?: return null)
}
