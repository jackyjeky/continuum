package com.continuum.android.media

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import com.continuum.android.protocol.AlbumDTO
import com.continuum.android.protocol.AssetsPageResponse
import com.continuum.android.protocol.PhotoAssetDTO
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.format.DateTimeFormatter

interface MediaLibraryProvider {
    fun listAlbums(): List<AlbumDTO>
    fun fetchAssets(albumId: String, offset: Int, limit: Int): AssetsPageResponse
    fun renderThumbnailJpeg(assetId: String, sizePx: Int): ByteArray?
    fun openOriginal(assetId: String): MediaOriginalStream?
}

data class MediaOriginalStream(
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val stream: InputStream
)

class MediaStoreService(private val context: Context) : MediaLibraryProvider {
    private val resolver = context.contentResolver

    companion object {
        const val ALBUM_RECENTS = "smart:recents"
        const val ALBUM_VIDEOS = "smart:videos"
        const val ALBUM_SCREENSHOTS = "smart:screenshots"
    }

    override fun listAlbums(): List<AlbumDTO> {
        val albums = mutableListOf<AlbumDTO>()
        val recents = countAssets(null, null)
        albums.add(AlbumDTO(ALBUM_RECENTS, "Recents", recents.first, recents.second, "recents"))

        val videos = countAssets(
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?",
            arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
        )
        if (videos.first > 0) {
            albums.add(AlbumDTO(ALBUM_VIDEOS, "Videos", videos.first, videos.second, "videos"))
        }

        val bucketCounts = linkedMapOf<String, Triple<String, Int, String?>>()
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        runCatching {
            resolver.query(uri, projection, selection, args, "${MediaStore.Files.FileColumns.DATE_ADDED} DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val bIdCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
                val bNameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                while (c.moveToNext()) {
                    val bId = c.getString(bIdCol) ?: continue
                    val bName = c.getString(bNameCol) ?: "Album"
                    val isVideo = c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val assetId = "${if (isVideo) "v" else "i"}:${c.getLong(idCol)}"
                    val prev = bucketCounts[bId]
                    bucketCounts[bId] = if (prev == null) Triple(bName, 1, assetId)
                    else Triple(prev.first, prev.second + 1, prev.third)
                }
            }
        }

        val screenshotBucket = bucketCounts.entries.firstOrNull { it.value.first.equals("Screenshots", ignoreCase = true) }
        if (screenshotBucket != null) {
            albums.add(
                AlbumDTO(
                    ALBUM_SCREENSHOTS,
                    "Screenshots",
                    screenshotBucket.value.second,
                    screenshotBucket.value.third,
                    "screenshots"
                )
            )
        }

        bucketCounts.forEach { (bId, triple) ->
            if (bId != screenshotBucket?.key) {
                albums.add(AlbumDTO("bucket:$bId", triple.first, triple.second, triple.third, "user"))
            }
        }
        return albums
    }

    override fun fetchAssets(albumId: String, offset: Int, limit: Int): AssetsPageResponse {
        val (extraSel, extraArgs) = when {
            albumId == ALBUM_VIDEOS ->
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?" to arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
            albumId == ALBUM_SCREENSHOTS ->
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND LOWER(${MediaStore.Images.Media.BUCKET_DISPLAY_NAME}) = ?" to arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
                    "screenshots"
                )
            albumId.startsWith("bucket:") ->
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.Images.Media.BUCKET_ID} = ?" to arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
                    albumId.removePrefix("bucket:")
                )
            else ->
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)" to arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
                )
        }

        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.WIDTH,
            MediaStore.Files.FileColumns.HEIGHT,
            MediaStore.Video.VideoColumns.DURATION,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.SIZE
        )

        val all = mutableListOf<PhotoAssetDTO>()
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 120)
        var total = 0

        runCatching {
            resolver.query(uri, projection, extraSel, extraArgs, "${MediaStore.Files.FileColumns.DATE_ADDED} DESC")?.use { c ->
                total = c.count
                if (c.moveToPosition(safeOffset)) {
                    var taken = 0
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                    val wCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.WIDTH)
                    val hCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.HEIGHT)
                    val durCol = c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)

                    do {
                        val isVideo = c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                        val rawId = c.getLong(idCol)
                        val durMs = if (isVideo && durCol >= 0 && !c.isNull(durCol)) c.getLong(durCol) else 0L
                        val addedSec = c.getLong(dateCol)
                        val iso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(addedSec.coerceAtLeast(0L)))
                        all.add(
                            PhotoAssetDTO(
                                id = "${if (isVideo) "v" else "i"}:$rawId",
                                filename = c.getString(nameCol) ?: if (isVideo) "video_$rawId.mp4" else "photo_$rawId.jpg",
                                mediaType = if (isVideo) "video" else "photo",
                                width = c.getInt(wCol),
                                height = c.getInt(hCol),
                                duration = durMs / 1000.0,
                                createdAt = iso,
                                isFavorite = false,
                                hasLivePhoto = false,
                                fileSize = c.getLong(sizeCol)
                            )
                        )
                        taken++
                    } while (taken < safeLimit && c.moveToNext())
                }
            }
        }

        return AssetsPageResponse(
            albumId = albumId,
            total = total,
            offset = safeOffset,
            limit = safeLimit,
            assets = all
        )
    }

    override fun renderThumbnailJpeg(assetId: String, sizePx: Int): ByteArray? {
        val uri = parseAssetUri(assetId) ?: return null
        val bounded = sizePx.coerceIn(64, 1280)
        val bitmap: Bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.loadThumbnail(uri, Size(bounded, bounded), null)
            } else {
                val id = assetId.substringAfter(":").toLongOrNull() ?: return null
                @Suppress("DEPRECATION")
                if (assetId.startsWith("v:")) {
                    MediaStore.Video.Thumbnails.getThumbnail(resolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                } else {
                    MediaStore.Images.Thumbnails.getThumbnail(resolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
                }
            }
        }.getOrNull() ?: runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return null

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
        return out.toByteArray()
    }

    override fun openOriginal(assetId: String): MediaOriginalStream? {
        val uri = parseAssetUri(assetId) ?: return null
        var filename = if (assetId.startsWith("v:")) "video.mp4" else "photo.jpg"
        var sizeBytes = 0L
        var mimeType = resolver.getType(uri) ?: if (assetId.startsWith("v:")) "video/mp4" else "image/jpeg"

        resolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { filename = it }
                sizeBytes = c.getLong(1)
                c.getString(2)?.takeIf { it.isNotBlank() }?.let { mimeType = it }
            }
        }
        val stream = resolver.openInputStream(uri) ?: return null
        return MediaOriginalStream(filename = filename, mimeType = mimeType, sizeBytes = sizeBytes, stream = stream)
    }

    private fun countAssets(extraWhere: String?, extraArgs: Array<String>?): Pair<Int, String?> {
        val uri = MediaStore.Files.getContentUri("external")
        val sel = extraWhere ?: "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
        val args = extraArgs ?: arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        return runCatching {
            resolver.query(
                uri,
                arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE),
                sel,
                args,
                "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
            )?.use { c ->
                val count = c.count
                val cover = if (c.moveToFirst()) {
                    val isVideo = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    "${if (isVideo) "v" else "i"}:${c.getLong(0)}"
                } else null
                count to cover
            } ?: (0 to null)
        }.getOrDefault(0 to null)
    }

    private fun parseAssetUri(assetId: String): Uri? {
        val (prefix, numStr) = assetId.split(":").takeIf { it.size == 2 } ?: return null
        val id = numStr.toLongOrNull() ?: return null
        return when (prefix) {
            "v" -> ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            "i" -> ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            else -> null
        }
    }
}
