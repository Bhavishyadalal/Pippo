package com.bhavishyadalal.pippo.playback

internal data class DownloadAttemptOwnership(
    val id: String?,
    val startedAt: Long,
    val updatedAt: Long,
) {
    fun isSameAttempt(other: DownloadAttemptOwnership): Boolean =
        if (id != null || other.id != null) id == other.id else startedAt == other.startedAt

    fun supersedes(previous: DownloadAttemptOwnership): Boolean =
        if (isSameAttempt(previous)) updatedAt >= previous.updatedAt
        else startedAt > previous.startedAt || (startedAt == previous.startedAt && updatedAt > previous.updatedAt)
}

internal fun hasReadableDownloadCoverage(length: Long, spans: Sequence<Pair<Long, Long>>): Boolean {
    if (length <= 0) return false
    var covered = 0L
    for ((start, size) in spans) {
        if (start > covered) return false
        if (start < 0 || size <= 0 || start > Long.MAX_VALUE - size) continue
        covered = maxOf(covered, start + size)
        if (covered >= length) return true
    }
    return false
}
