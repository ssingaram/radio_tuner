package com.ssingaram.radiotuner.core

/** One synced item. A null [value] records that it was deleted, so another device does not bring it back. */
data class SyncEntry(val value: String?, val at: Long)

/**
 * Merges settings item by item: for each one the latest change wins, wherever it was made. The result
 * does not depend on the order in which devices sync, and nothing is lost if two write at once,
 * because each device still holds its own changes and adds them back next time.
 */
object Sync {
    fun merge(a: Map<String, SyncEntry>, b: Map<String, SyncEntry>): Map<String, SyncEntry> {
        val out = LinkedHashMap(a)
        for ((k, e) in b) out[k] = out[k]?.let { newer(it, e) } ?: e
        return out
    }

    private fun newer(a: SyncEntry, b: SyncEntry) = when {
        a.at != b.at -> if (a.at > b.at) a else b
        else -> if ((a.value ?: "") >= (b.value ?: "")) a else b
    }

    /** Dates whatever differs between [last], the state after the previous sync, and [now]. Keys outside [managed] pass through. */
    fun stamp(last: Map<String, SyncEntry>, now: Map<String, String>, time: Long, managed: (String) -> Boolean = { true }): Map<String, SyncEntry> {
        val out = LinkedHashMap(last)
        for ((k, v) in now) { val old = last[k]; if (old?.value != v) out[k] = SyncEntry(v, maxOf(time, (old?.at ?: 0) + 1)) }
        for ((k, e) in last) if (e.value != null && k !in now && managed(k)) out[k] = SyncEntry(null, maxOf(time, e.at + 1))
        return out
    }

    /** A device joining an existing file adds what it has, but never overrides what is already there. */
    fun joining(now: Map<String, String>): Map<String, SyncEntry> = now.mapValues { SyncEntry(it.value, 1) }

    /** Forgets deletions once every device has had a year to hear about them. */
    fun tidy(m: Map<String, SyncEntry>, time: Long): Map<String, SyncEntry> = m.filterValues { it.value != null || time - it.at < 365L * 24 * 3600 * 1000 }
}
