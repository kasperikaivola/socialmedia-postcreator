package app.medley.android

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.FileProvider
import app.medley.platform.Outbox
import app.medley.platform.OutputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object Outputs {
    fun dir(context: Context) = File(context.cacheDir, "out").apply { mkdirs() }

    /** Finished files are copies; the gallery holds what the user saved. */
    fun tidy(context: Context) {
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000
        dir(context).listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }
}

class AndroidOutbox(private val context: Context) : Outbox {
    override suspend fun writeImage(image: ImageBitmap, name: String, quality: Int): OutputFile = withContext(Dispatchers.IO) {
        val f = File(Outputs.dir(context), "$name-${System.nanoTime()}.jpg")
        f.outputStream().buffered().use { check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, quality, it)) { "Could not write the picture" } }
        OutputFile(f.path, isVideo = false)
    }

    /** Adds to the shared gallery through MediaStore, which needs no storage permission. */
    override suspend fun saveToGallery(files: List<OutputFile>) = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        files.forEachIndexed { i, f ->
            val r = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "Medley_$stamp" + (if (files.size > 1) "_${i + 1}" else "") + if (f.isVideo) ".mp4" else ".jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, mime(f))
                put(MediaStore.MediaColumns.RELATIVE_PATH, (if (f.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Medley")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val home = if (f.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = checkNotNull(r.insert(home, values)) { "The gallery did not accept the file" }
            try {
                checkNotNull(r.openOutputStream(uri)).use { out -> File(f.path).inputStream().use { it.copyTo(out, 1 shl 16) } }
                r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { r.delete(uri, null, null); throw e }
        }
    }

    override fun share(files: List<OutputFile>) {
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", File(it.path)) })
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime(files[0])
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newUri(context.contentResolver, "Medley", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun mime(f: OutputFile) = if (f.isVideo) "video/mp4" else "image/jpeg"
}
