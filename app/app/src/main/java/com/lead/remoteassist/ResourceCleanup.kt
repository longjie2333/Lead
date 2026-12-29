package com.lead.remoteassist

import android.util.Log

internal fun releaseSafely(resource: String, release: () -> Unit) {
    runCatching(release).onFailure { Log.e("LeadCleanup", "Release failed: $resource", it) }
}
