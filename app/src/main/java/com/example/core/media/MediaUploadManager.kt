package com.example.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.io.File
import com.example.core.config.AppConfig
import com.example.core.network.SupabaseStorageApi
import com.example.core.network.SupabasePostgrestApi
import com.example.core.network.ModerationGatewayResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.util.UUID

sealed class UploadProgressState {
    data object Idle : UploadProgressState()
    data class Validating(val fileName: String) : UploadProgressState()
    data class Uploading(val progress: Float, val fileName: String) : UploadProgressState()
    data class Success(
        val publicUrl: String,
        val mediaType: String,
        val storagePath: String? = null,
        val storageProvider: String = "supabase",
    ) : UploadProgressState()
    data class Failed(val message: String) : UploadProgressState()
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class MediaUploadManager(
    private val context: Context,
    private val storageApi: SupabaseStorageApi,
    private val postgrestApi: SupabasePostgrestApi,
) {
    private val b2HttpClient = OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    companion object {
        const val MAX_IMAGE_BYTES = 12L * 1024L * 1024L // 12 MB moderation limit\n        const val MAX_SOURCE_IMAGE_BYTES = 100L * 1024L * 1024L // allow large originals to be compressed locally
        const val MAX_VIDEO_BYTES = 50L * 1024L * 1024L // 50 MB compressed upload limit
        const val MAX_SOURCE_VIDEO_BYTES = 500L * 1024L * 1024L // source processing guard
        const val VIDEO_OUTPUT_HEIGHT = 720
        const val VIDEO_TARGET_BITRATE = 2_000_000
        const val MAX_IMAGE_DIMENSION = 1920
    }

    fun uploadVideoPost(
        uri: Uri,
        ownerId: String,
    ): Flow<UploadProgressState> = channelFlow {
        if (!AppConfig.isSupabaseConfigured) {
            send(UploadProgressState.Failed("Skillect is getting ready. Please try again soon."))
            return@channelFlow
        }
        if (ownerId.isBlank() || ownerId.contains("/") || ownerId.contains("..")) {
            send(UploadProgressState.Failed("Sign in before uploading media."))
            return@channelFlow
        }

        val (mimeType, resolvedFileName) = withContext(Dispatchers.IO) {
            (context.contentResolver.getType(uri) ?: "application/octet-stream") to resolveFileName(uri)
        }
        val isVideo = mimeType.startsWith("video/")
        if (!isVideo) {
            send(UploadProgressState.Failed("Please choose a video for your post."))
            return@channelFlow
        }
        val supportedVideoTypes = setOf("video/mp4", "video/webm", "video/quicktime")
        if (isVideo && mimeType.lowercase() !in supportedVideoTypes) {
            send(UploadProgressState.Failed("Please choose a supported video."))
            return@channelFlow
        }

        val fileName = resolvedFileName ?: "upload_${UUID.randomUUID()}"
        send(UploadProgressState.Validating("Compressing $fileName"))
        val sourceSize = withContext(Dispatchers.IO) {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }
        if (sourceSize > MAX_SOURCE_VIDEO_BYTES) {
            send(UploadProgressState.Failed("This video is too large to process. Please choose a video under 500 MB."))
            return@channelFlow
        }
        val compressedFile = try {
            compressVideo(uri)
        } catch (_: Exception) {
            null
        }
        if (compressedFile == null || !compressedFile.exists() || compressedFile.length() <= 0L) {
            compressedFile?.delete()
            send(UploadProgressState.Failed("We couldn’t compress this video on your device. Please try another video."))
            return@channelFlow
        }
        if (compressedFile.length() > MAX_VIDEO_BYTES) {
            compressedFile.delete()
            send(UploadProgressState.Failed("This video is still over 50 MB after compression. Please choose a shorter video."))
            return@channelFlow
        }
        val compressedSize = compressedFile.length()
        val finalMime = "video/mp4"
        send(UploadProgressState.Uploading(0.05f, fileName))
        val requestBody = ProgressFileRequestBody(
            file = compressedFile,
            mediaType = finalMime.toMediaTypeOrNull(),
            onProgress = { ratio ->
                trySend(UploadProgressState.Uploading(ratio.coerceIn(0.05f, 0.98f), fileName))
            },
        )

        try {
            val authorization = try {
                postgrestApi.b2MediaAction(
                    mapOf(
                        "action" to "create_upload_url",
                        "purpose" to "video",
                        "mime_type" to finalMime,
                        "file_size" to compressedSize,
                    ),
                )
            } catch (_: Exception) {
                send(UploadProgressState.Failed("We couldn’t prepare secure video storage. Please try again."))
                return@channelFlow
            }
            if (!authorization.isSuccessful) {
                send(UploadProgressState.Failed("We couldn’t prepare secure video storage. Please try again."))
                return@channelFlow
            }
            val details = runCatching { org.json.JSONObject(authorization.body()?.string().orEmpty()) }.getOrNull()
            val uploadUrl = details?.optString("upload_url").orEmpty()
            val objectKey = details?.optString("object_key").orEmpty()
            if (!uploadUrl.startsWith("https://") || !objectKey.startsWith(ownerId + "/posts/") || objectKey.contains("..")) {
                send(UploadProgressState.Failed("Secure video storage returned an invalid upload address. Please try again."))
                return@channelFlow
            }
            val uploaded = try {
                withContext(Dispatchers.IO) {
                    b2HttpClient.newCall(
                        Request.Builder()
                            .url(uploadUrl)
                            .header("Content-Type", finalMime)
                            .put(requestBody)
                            .build(),
                    ).execute().use { it.isSuccessful }
                }
            } catch (_: Exception) {
                false
            }
            if (!uploaded) {
                send(UploadProgressState.Failed("We couldn’t upload this video. Please try again."))
                return@channelFlow
            }
            send(UploadProgressState.Success("", "video", objectKey, "b2"))
        } finally {
            compressedFile.delete()
        }
    }

    suspend fun uploadProfileImage(uri: Uri, ownerId: String, kind: String): Result<String> = withContext(Dispatchers.IO) {
        if (!AppConfig.isSupabaseConfigured) return@withContext Result.failure(IllegalStateException("Skillect is getting ready. Please try again soon."))
        if (kind != "avatar" && kind != "cover") return@withContext Result.failure(IllegalArgumentException("Please choose a profile photo."))
        if (ownerId.isBlank() || ownerId.contains("/") || ownerId.contains("..")) {
            return@withContext Result.failure(IllegalArgumentException("Please sign in and try again."))
        }
        val mimeType = context.contentResolver.getType(uri).orEmpty()
        if (!mimeType.startsWith("image/")) return@withContext Result.failure(IllegalArgumentException("Choose an image."))
        val bytes = compressImage(uri) ?: return@withContext Result.failure(IllegalArgumentException("This photo couldn’t be prepared. Please choose another photo."))
        val fileName = "$ownerId/$kind-${UUID.randomUUID()}.jpg"
        try {
            val response = storageApi.uploadObject(
                bucket = "avatars",
                path = fileName,
                contentType = "image/jpeg",
                body = bytes.toRequestBody("image/jpeg".toMediaType()),
            )
            if (!response.isSuccessful) {
                Result.failure(IllegalStateException("We couldn’t update your profile photo. Please try again."))
            } else {
                Result.success("${AppConfig.supabaseUrl.trimEnd('/')}/storage/v1/object/public/avatars/$fileName")
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException("We couldn’t update your profile photo. Please try again."))
        }
    }

    suspend fun uploadImagePost(
        uri: Uri,
        content: String,
        tags: List<String>,
        category: String,
        communityId: String?,
    ): Result<ModerationGatewayResponse> = withContext(Dispatchers.IO) {
        if (!AppConfig.isSupabaseConfigured) return@withContext Result.failure(IllegalStateException("Skillect is getting ready. Please try again soon."))
        val mimeType = context.contentResolver.getType(uri).orEmpty()
        if (!mimeType.startsWith("image/")) return@withContext Result.failure(IllegalArgumentException("Choose an image file."))
        val fileName = resolveFileName(uri) ?: "skillect_image.jpg"
        val bytes = compressImage(uri) ?: return@withContext Result.failure(IllegalArgumentException("This photo couldn’t be prepared. Please choose another photo."))
        if (bytes.size > MAX_IMAGE_BYTES) return@withContext Result.failure(IllegalArgumentException("This photo is too large. Please choose a smaller one."))
        val part = MultipartBody.Part.createFormData(
            "file",
            fileName.substringBeforeLast(".", fileName) + ".jpg",
            bytes.toRequestBody("image/jpeg".toMediaType()),
        )
        val contentPart = content.toRequestBody("text/plain".toMediaType())
        val tagsPart = JSONArray(tags).toString().toRequestBody("application/json".toMediaType())
        val categoryPart = category.toRequestBody("text/plain".toMediaType())
        val communityPart = communityId?.toRequestBody("text/plain".toMediaType())
        try {
            val response = postgrestApi.moderateMedia(part, contentPart, tagsPart, categoryPart, communityPart)
            if (!response.isSuccessful) {
                Result.failure(IllegalStateException("We couldn’t publish your photo. Please try again."))
            } else {
                val result = response.body()
                if ((result?.postId ?: result?.id).isNullOrBlank()) Result.failure(IllegalStateException("We couldn’t publish your photo. Please try again."))
                else Result.success(result!!)
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException("We couldn’t publish your photo. Please try again."))
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }

    private fun compressImage(uri: Uri): ByteArray? {
        return try {
            // Accept larger camera originals and compress them locally before the
            // 12 MB moderation/B2 upload limit is applied.
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_SOURCE_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } ?: return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (bounds.outWidth / sampleSize > MAX_IMAGE_DIMENSION ||
                bounds.outHeight / sampleSize > MAX_IMAGE_DIMENSION
            ) {
                sampleSize *= 2
            }
            var bitmap = BitmapFactory.decodeByteArray(
                rawBytes,
                0,
                rawBytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            ) ?: return null

            var result: ByteArray? = null
            while (result == null && bitmap.width >= 720 && bitmap.height >= 720) {
                for (quality in intArrayOf(88, 82, 76, 70, 64, 58)) {
                    val output = ByteArrayOutputStream()
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) continue
                    if (output.size().toLong() <= MAX_IMAGE_BYTES) {
                        result = output.toByteArray()
                        break
                    }
                }
                if (result == null) {
                    val nextWidth = (bitmap.width * 0.82f).toInt().coerceAtLeast(720)
                    val nextHeight = (bitmap.height * 0.82f).toInt().coerceAtLeast(720)
                    if (nextWidth == bitmap.width && nextHeight == bitmap.height) break
                    val smaller = Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                    bitmap.recycle()
                    bitmap = smaller
                }
            }
            if (result == null) {
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 55, output)
                result = output.toByteArray().takeIf { it.size.toLong() <= MAX_IMAGE_BYTES }
            }
            bitmap.recycle()
            result
        } catch (_: Exception) {
            null
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun compressVideo(uri: Uri): File? {
        val metadata = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().let { retriever ->
                    try {
                        retriever.setDataSource(context, uri)
                        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        height to durationMs
                    } finally {
                        retriever.release()
                    }
                }
            }.getOrNull()
        }
        val sourceHeight = metadata?.first
        val durationMs = metadata?.second?.takeIf { it > 0L }
        // Reserve room for audio and container overhead so the final MP4 stays
        // below B2's strict 50 MB upload limit, including long recordings.
        val durationSeconds = (durationMs ?: 60_000L) / 1000.0
        val estimatedVideoBitrate = (((MAX_VIDEO_BYTES - 2L * 1024L * 1024L) * 8.0 / durationSeconds) * 0.82)
            .toInt()
            .coerceIn(180_000, VIDEO_TARGET_BITRATE)
        val attempts = listOf(
            estimatedVideoBitrate to if (estimatedVideoBitrate >= 700_000) VIDEO_OUTPUT_HEIGHT else 480,
            (estimatedVideoBitrate * 0.72).toInt().coerceAtLeast(180_000) to 480,
            (estimatedVideoBitrate * 0.50).toInt().coerceAtLeast(160_000) to 360,
        ).distinct()

        for ((bitrate, outputHeight) in attempts) {
            val output = File(context.cacheDir, "skillect_${UUID.randomUUID()}.mp4")
            val completed = CompletableDeferred<File?>()
            var transformer: Transformer? = null
            try {
                withContext(Dispatchers.Main.immediate) {
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: androidx.media3.transformer.ExportResult,
                        ) {
                            completed.complete(output.takeIf { it.exists() && it.length() > 0L })
                        }

                        override fun onError(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: androidx.media3.transformer.ExportResult,
                            exportException: androidx.media3.transformer.ExportException,
                        ) {
                            completed.complete(null)
                        }
                    }
                    val videoEffects = if (sourceHeight == null || sourceHeight > outputHeight) {
                        listOf(Presentation.createForHeight(outputHeight))
                    } else {
                        emptyList()
                    }
                    val encoderFactory = DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(bitrate)
                                .build(),
                        )
                        .build()
                    transformer = Transformer.Builder(context)
                        .setEncoderFactory(encoderFactory)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(listener)
                        .build()
                    val editedMedia = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                        .setEffects(Effects(emptyList(), videoEffects))
                        .build()
                    transformer?.start(editedMedia, output.absolutePath)
                }
                val result = withTimeout(15 * 60 * 1000L) { completed.await() }
                if (result != null && result.length() <= MAX_VIDEO_BYTES) return result
            } catch (error: kotlinx.coroutines.CancellationException) {
                output.delete()
                throw error
            } catch (_: Exception) {
                // Try a lower bitrate/resolution for devices that struggle with
                // the first encoder configuration or produce a file over 50 MB.
            } finally {
                if (!completed.isCompleted) {
                    withContext(Dispatchers.Main.immediate) { transformer?.cancel() }
                }
            }
            output.delete()
        }
        return null
    }

}


private class ProgressFileRequestBody(
    private val file: File,
    private val mediaType: MediaType?,
    private val onProgress: (Float) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val totalBytes = file.length()
        var uploadedBytes = 0L
        var lastReportedProgress = 0f
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sink.write(buffer, 0, count)
                uploadedBytes += count
                val progress = if (totalBytes > 0L) uploadedBytes.toFloat() / totalBytes else 1f
                if (progress - lastReportedProgress >= 0.01f || progress >= 1f) {
                    lastReportedProgress = progress
                    onProgress(progress)
                }
            }
        }
    }
}
