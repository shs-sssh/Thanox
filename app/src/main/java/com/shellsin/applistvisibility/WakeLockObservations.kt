package com.shellsin.applistvisibility

import org.json.JSONArray
import org.json.JSONObject

/**
 * A WakeLock tuple discovered in system_server.
 * heldCount tracks live Binder tokens for this (tag, flags, package, user) tuple.
 */
internal data class WakeLockObservation(
    val tag: String,
    val flags: Int,
    val packageName: String,
    val userId: Int,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val heldCount: Int,
    val blocked: Boolean
) {
    val isHeld: Boolean get() = heldCount > 0
    val key: String get() = "$userId:$packageName:$flags:$tag"
}

internal object WakeLockObservationCodec {
    fun encode(items: List<WakeLockObservation>): String =
        JSONArray().apply {
            items.forEach { item ->
                put(
                    JSONObject()
                        .put("tag", item.tag)
                        .put("flags", item.flags)
                        .put("packageName", item.packageName)
                        .put("userId", item.userId)
                        .put("firstSeenAt", item.firstSeenAt)
                        .put("lastSeenAt", item.lastSeenAt)
                        .put("heldCount", item.heldCount)
                        .put("blocked", item.blocked)
                )
            }
        }.toString()

    fun decode(raw: String?): List<WakeLockObservation> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val row = array.optJSONObject(index) ?: continue
                    val tag = row.optString("tag")
                    val pkg = row.optString("packageName")
                    val userId = row.optInt("userId", -1)
                    if (tag.isBlank() || pkg.isBlank() || userId < 0) continue
                    add(
                        WakeLockObservation(
                            tag = tag,
                            flags = row.optInt("flags"),
                            packageName = pkg,
                            userId = userId,
                            firstSeenAt = row.optLong("firstSeenAt"),
                            lastSeenAt = row.optLong("lastSeenAt"),
                            heldCount = row.optInt("heldCount").coerceAtLeast(0),
                            blocked = row.optBoolean("blocked")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
