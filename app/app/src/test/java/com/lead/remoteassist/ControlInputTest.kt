package com.lead.remoteassist

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlInputTest {
    private fun tap() = JSONObject().put("action", "tap").put("x", 0.5).put("y", 0.5)
    private fun stroke() = JSONObject().put("startX", 0).put("startY", 0).put("endX", 1).put("endY", 1)

    @Test fun rejectsInvalidCoordinatesAndMissingRequiredValues() {
        for (value in listOf(-0.1, 1.1, "0.5", JSONObject.NULL)) {
            assertNull(controlInput(tap().put("x", value)))
        }
        assertNull(controlInput(tap().apply { remove("y") }))
        assertNull(controlInput(JSONObject().put("action", "swipe").put("startX", 0)))
    }

    @Test fun rejectsInvalidDurationWithoutClamping() {
        for (value in listOf(-1, 0, 2001, 12.5, "120", JSONObject.NULL)) {
            assertNull(controlInput(tap().put("durationMs", value)))
        }
        assertNull(controlInput(tap().put("action", "longPress").put("durationMs", 549)))
        assertEquals(2000L, controlInput(tap().put("durationMs", 2000))?.durationMs)
    }

    @Test fun validatesEveryPointerAndNeverTruncates() {
        fun multi(count: Int) = JSONObject().put("action", "multiSwipe")
            .put("pointers", JSONArray().apply { repeat(count) { put(stroke()) } })
        assertNull(controlInput(multi(0)))
        assertNull(controlInput(multi(6)))
        assertEquals(5, controlInput(multi(5))?.strokes?.size)
        val invalid = multi(2)
        invalid.getJSONArray("pointers").getJSONObject(1).put("endY", 2)
        assertNull(controlInput(invalid))
        assertNull(controlInput(multi(1).put("pointers", JSONArray().put(1))))
    }

    @Test fun acceptsIntegerDurationsProducedByBrowserGestures() {
        for (duration in listOf(60, 80, 160, 237, 284, 900)) {
            val swipe = stroke().put("action", "swipe").put("durationMs", duration)
            assertEquals(duration.toLong(), controlInput(swipe)?.durationMs)
            val multi = JSONObject().put("action", "multiSwipe").put("durationMs", duration)
                .put("pointers", JSONArray().put(stroke()).put(stroke()))
            assertEquals(duration.toLong(), controlInput(multi)?.durationMs)
            assertEquals(2, controlInput(multi)?.strokes?.size)
        }
    }

    @Test fun preservesSupportedActionsAndDefaults() {
        assertEquals(120L, controlInput(tap())?.durationMs)
        assertEquals(650L, controlInput(tap().put("action", "longPress"))?.durationMs)
        for (action in listOf("home", "back", "recents")) assertNotNull(controlInput(JSONObject().put("action", action)))
        assertNull(controlInput(JSONObject().put("action", "pointer")))
        assertNull(controlInput(JSONObject().put("action", "unknown")))
        assertNotNull(controlInput(stroke().put("action", "swipe")))
    }
}
