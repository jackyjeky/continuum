package com.continuum.android.session

import com.continuum.android.protocol.TransferStatus

/**
 * Rate-limits transfer progress updates to 10–15 Hz while always flushing initial (`0%`),
 * status transitions, `100%`, and terminal states (`COMPLETED`, `FAILED`, `CANCELLED`).
 */
class TransferProgressThrottler(
    private val minIntervalMs: Long = 100L,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class Snapshot(val atMs: Long, val status: TransferStatus)

    private val last = HashMap<String, Snapshot>()

    @Synchronized
    fun shouldEmit(
        id: String,
        status: TransferStatus,
        bytesTransferred: Long,
        totalBytes: Long
    ): Boolean {
        val isTerminal = status == TransferStatus.COMPLETED ||
            status == TransferStatus.FAILED ||
            status == TransferStatus.CANCELLED
        if (isTerminal) {
            last.remove(id)
            return true
        }
        val now = clockMs()
        val prev = last[id]
        val isCompleteBytes = totalBytes > 0L && bytesTransferred >= totalBytes
        val emit = prev == null ||
            prev.status != status ||
            isCompleteBytes ||
            (now - prev.atMs) >= minIntervalMs
        if (emit) {
            last[id] = Snapshot(now, status)
        }
        return emit
    }

    @Synchronized
    fun clear(id: String) {
        last.remove(id)
    }
}
