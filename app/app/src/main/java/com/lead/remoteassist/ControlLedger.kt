package com.lead.remoteassist

internal enum class ControlResult { COMPLETED, CANCELLED, REJECTED, UNKNOWN }

/** Main-thread owned. Eviction retains the high-water mark so old IDs stay spent. */
internal class ControlLedger {
    internal class Record(val payload: String, var result: ControlResult? = null)
    private var scope = ""
    private var highest = 0L
    private var ordered = true
    private val records = linkedMapOf<Long, Record>()

    fun enter(scope: String) {
        if (this.scope == scope) return
        this.scope = scope
        highest = 0
        ordered = true
        records.clear()
    }

    fun find(id: Long): Record? = records[id]

    fun claim(id: Long, payload: String): Record? {
        if (id !in 1..9_007_199_254_740_991L || id <= highest) return null
        if (!ordered || id != highest + 1) {
            ordered = false
            return null
        }
        highest = id
        val record = Record(payload)
        records[id] = record
        if (records.size > 64) records.remove(records.keys.first())
        return record
    }
}
