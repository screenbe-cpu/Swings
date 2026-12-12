package com.swings.lab.video

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

data class SavedClipItem(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val dateAddedSec: Long,
    val tag: String
)

object ClipRepository {

    fun queryClips(context: Context): List<SavedClipItem> {
        val result = mutableListOf<SavedClipItem>()
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED
        )
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("%SwingsTest%")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            resolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "clip.mp4"
                    val durationMs = cursor.getLong(durCol).coerceAtLeast(0L)
                    val dateAdded = cursor.getLong(dateCol)
                    val tag = when {
                        name.startsWith("SHOT_") -> "SHOT"
                        name.startsWith("PRACTICE_") -> "PRACTICE"
                        else -> "MANUAL"
                    }
                    val contentUri = ContentUris.withAppendedId(collection, id)
                    result.add(
                        SavedClipItem(
                            uri = contentUri,
                            displayName = name,
                            durationMs = durationMs,
                            dateAddedSec = dateAdded,
                            tag = tag
                        )
                    )
                }
            }
        }
        return result
    }

    fun deleteClip(context: Context, uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }
}
