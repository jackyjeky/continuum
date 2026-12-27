package com.continuum.android.network

import com.continuum.android.protocol.ContinuumProtocol

data class ChunkPlan(
    val useChunked: Boolean,
    val totalChunks: Int,
    val chunkSizeBytes: Int
)

/** Pure JVM chunking policy for uploads (`<= 4 MiB` single-shot streaming, `> 4 MiB` chunked). */
object TransferChunking {
    const val CHUNK_SIZE_BYTES: Int = ContinuumProtocol.CHUNK_SIZE_BYTES

    fun planUpload(
        fileSizeBytes: Long,
        chunkSizeBytes: Int = CHUNK_SIZE_BYTES
    ): ChunkPlan {
        require(chunkSizeBytes > 0) { "chunkSizeBytes must be positive" }
        return when {
            fileSizeBytes < 0L -> ChunkPlan(
                useChunked = true,
                totalChunks = 0,
                chunkSizeBytes = chunkSizeBytes
            )
            fileSizeBytes == 0L -> ChunkPlan(
                useChunked = false,
                totalChunks = 1,
                chunkSizeBytes = chunkSizeBytes
            )
            fileSizeBytes <= chunkSizeBytes.toLong() -> ChunkPlan(
                useChunked = false,
                totalChunks = 1,
                chunkSizeBytes = chunkSizeBytes
            )
            else -> {
                val total = ((fileSizeBytes + chunkSizeBytes.toLong() - 1L) / chunkSizeBytes.toLong()).toInt()
                ChunkPlan(
                    useChunked = true,
                    totalChunks = total,
                    chunkSizeBytes = chunkSizeBytes
                )
            }
        }
    }
}
