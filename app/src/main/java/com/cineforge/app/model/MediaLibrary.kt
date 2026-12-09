package com.cineforge.app.model

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat

data class LibraryItem(
    val uri: Uri,
    val name: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val dateAdded: Long,
    val album: String,
)

data class SongItem(
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
)

enum class MediaAccess { FULL, PARTIAL, NONE }

/** Reads the phone's videos, photos and music straight from Android's media store. */
object MediaLibrary {

    private val thumbCache = LruCache<String, ImageBitmap>(400)

    fun visualPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun audioPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun granted(context: Context, p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun visualAccess(context: Context): MediaAccess = when {
        Build.VERSION.SDK_INT >= 33 &&
            (granted(context, Manifest.permission.READ_MEDIA_VIDEO) || granted(context, Manifest.permission.READ_MEDIA_IMAGES)) -> MediaAccess.FULL
        Build.VERSION.SDK_INT >= 34 && granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        Build.VERSION.SDK_INT < 33 && granted(context, Manifest.permission.READ_EXTERNAL_STORAGE) -> MediaAccess.FULL
        else -> MediaAccess.NONE
    }

    fun audioAccess(context: Context): Boolean = audioPermissions().all { granted(context, it) }

    fun loadVisual(context: Context): List<LibraryItem> {
        val items = mutableListOf<LibraryItem>()
        val videoUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val imageUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        runCatching {
            context.contentResolver.query(
                videoUri,
                arrayOf(
                    MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                ),
                null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    items.add(
                        LibraryItem(
                            ContentUris.withAppendedId(videoUri, id), c.getString(1) ?: "video", true,
                            c.getLong(2), c.getLong(3), c.getString(4) ?: "Other",
                        )
                    )
                }
            }
        }
        runCatching {
            context.contentResolver.query(
                imageUri,
                arrayOf(
                    MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                ),
                null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    items.add(
                        LibraryItem(
                            ContentUris.withAppendedId(imageUri, id), c.getString(1) ?: "photo", false,
                            0L, c.getLong(2), c.getString(3) ?: "Other",
                        )
                    )
                }
            }
        }
        return items.sortedByDescending { it.dateAdded }
    }

    fun loadSongs(context: Context): List<SongItem> {
        val songs = mutableListOf<SongItem>()
        val audioUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        runCatching {
            context.contentResolver.query(
                audioUri,
                arrayOf(
                    MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                ),
                "${MediaStore.Audio.Media.DURATION} > 1000", null, "${MediaStore.Audio.Media.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val artist = c.getString(2)
                    songs.add(
                        SongItem(
                            ContentUris.withAppendedId(audioUri, c.getLong(0)),
                            c.getString(1) ?: "Audio",
                            if (artist == null || artist == "<unknown>") "" else artist,
                            c.getLong(3),
                        )
                    )
                }
            }
        }
        return songs
    }

    fun thumbnail(context: Context, uri: Uri, size: Int = 320): ImageBitmap? {
        val key = uri.toString()
        thumbCache.get(key)?.let { return it }
        val bmp = runCatching { context.contentResolver.loadThumbnail(uri, Size(size, size), null).asImageBitmap() }.getOrNull()
        if (bmp != null) thumbCache.put(key, bmp)
        return bmp
    }
}
