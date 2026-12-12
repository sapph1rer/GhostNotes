package app.ghostnotes

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs slow work (Argon2id, big files) off the main thread. */
suspend fun <T> bg(block: () -> T): Result<T> = withContext(Dispatchers.Default) { runCatching(block) }

/** Copies text flagged as sensitive (hidden from clipboard previews) and clears it after a delay. */
object SecureClipboard {
    private val handler = Handler(Looper.getMainLooper())
    private var pending = false

    fun copy(ctx: Context, text: String, seconds: Int) {
        val clip = ClipData.newPlainText("GhostNotes", text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        pending = true
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ clearNow(ctx) }, seconds * 1000L)
    }

    /** Clears the clipboard only if the last thing we put there may still be on it. */
    fun clearNow(ctx: Context) {
        if (!pending) return
        pending = false
        handler.removeCallbacksAndMessages(null)
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
    }
}

class PickedFile(val name: String, val mime: String, val bytes: ByteArray)

/** Reads a file the user picked in the system picker; it never gets copied anywhere in plain form. */
fun readPicked(ctx: Context, uri: Uri): PickedFile {
    val cr = ctx.contentResolver
    val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "file"
    val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: error("Couldn't read the file")
    return PickedFile(name, cr.getType(uri) ?: "application/octet-stream", bytes)
}

fun writeTo(ctx: Context, uri: Uri, bytes: ByteArray) {
    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("Couldn't write the file")
}

/** Decodes an image no bigger than about `max` pixels on its long side, all in memory. */
fun decodeImage(bytes: ByteArray, max: Int = 2048): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > max) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/**
 * An anonymous in-memory file (memfd) for PdfRenderer, which needs a seekable descriptor.
 * It has no path and vanishes when closed, so the decrypted PDF never touches storage. Android 11+.
 */
fun memoryFile(bytes: ByteArray): ParcelFileDescriptor {
    require(Build.VERSION.SDK_INT >= 30)
    val fd = Os.memfd_create("ghostnotes", 0)
    try {
        var off = 0
        while (off < bytes.size) off += Os.write(fd, bytes, off, bytes.size - off)
        Os.lseek(fd, 0, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.dup(fd)
    } finally {
        Os.close(fd)
    }
}
