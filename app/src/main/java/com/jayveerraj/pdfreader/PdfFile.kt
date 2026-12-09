package com.jayveerraj.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class PageSize(val width: Int, val height: Int)

class PdfOpenException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { NotFound, Password, Damaged }
}

/**
 * An open PDF, drawn with Android's built-in PdfRenderer.
 * PdfRenderer can only do one thing at a time, so all its work runs on one private thread.
 */
class PdfFile private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val executor: ExecutorService,
    private val tempCopy: File?,
    /** Page sizes in PDF points (1/72 inch). */
    val pageSizes: List<PageSize>,
) {
    private val thread = executor.asCoroutineDispatcher()
    private var closed = false
    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    val pageCount get() = pageSizes.size

    fun cached(index: Int, width: Int): Bitmap? = cache.get(key(index, width))

    /** Draws page [index] [width] pixels wide, or returns null if the file was closed or memory ran out. */
    suspend fun render(index: Int, width: Int): Bitmap? = withContext(thread) {
        cache.get(key(index, width))?.let { return@withContext it }
        if (closed) return@withContext null
        try {
            renderer.openPage(index).use { page ->
                val bitmap = Bitmap.createBitmap(width, renderHeight(width, page.width, page.height), Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(key(index, width), bitmap)
                bitmap
            }
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        }
    }

    fun close() {
        executor.execute {
            closed = true
            cache.evictAll()
            renderer.close()
            descriptor.close()
            tempCopy?.delete()
            executor.shutdown()
        }
    }

    companion object {
        private const val TEMP_PREFIX = "opened-"

        private fun key(index: Int, width: Int) = "$index:$width"

        private fun cacheBytes() = (Runtime.getRuntime().maxMemory() / 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        /** Removes copies left behind if the app was stopped while a file was open. */
        fun deleteTempCopies(context: Context) {
            context.cacheDir.listFiles { file -> file.name.startsWith(TEMP_PREFIX) }?.forEach { it.delete() }
        }

        suspend fun open(context: Context, uri: Uri): PdfFile {
            val executor = Executors.newSingleThreadExecutor()
            try {
                return withContext(executor.asCoroutineDispatcher()) { openOnThread(context, uri, executor) }
            } catch (e: Throwable) {
                executor.shutdown()
                if (e is PdfOpenException || e is CancellationException || e !is Exception) throw e
                throw PdfOpenException(PdfOpenException.Reason.Damaged, e)
            }
        }

        private fun openOnThread(context: Context, uri: Uri, executor: ExecutorService): PdfFile {
            val direct = try {
                context.contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
            } catch (e: FileNotFoundException) {
                throw PdfOpenException(PdfOpenException.Reason.NotFound, e)
            } catch (e: SecurityException) {
                // Access to a recent file was taken back, for example after the file was moved.
                throw PdfOpenException(PdfOpenException.Reason.NotFound, e)
            }
            val isRegularFile = direct.statSize >= 0
            var tempCopy: File? = null
            val (descriptor, renderer) = try {
                direct to createRenderer(direct)
            } catch (e: Exception) {
                if (isRegularFile || (e !is IOException && e !is IllegalArgumentException)) throw e
                // Some apps share a stream that can only be read from start to end, but PdfRenderer
                // needs to jump around in the file, so it reads from a private copy instead.
                val copy = copyToCache(context, uri)
                tempCopy = copy
                try {
                    val fromCopy = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                    fromCopy to createRenderer(fromCopy)
                } catch (e2: Exception) {
                    copy.delete()
                    throw e2
                }
            }
            try {
                val sizes = List(renderer.pageCount) { index ->
                    renderer.openPage(index).use { PageSize(it.width.coerceAtLeast(1), it.height.coerceAtLeast(1)) }
                }
                if (sizes.isEmpty()) throw PdfOpenException(PdfOpenException.Reason.Damaged)
                return PdfFile(descriptor, renderer, executor, tempCopy, sizes)
            } catch (e: Exception) {
                renderer.close()
                descriptor.close()
                tempCopy?.delete()
                throw e as? PdfOpenException ?: PdfOpenException(PdfOpenException.Reason.Damaged, e)
            }
        }

        /** Opens the renderer, or closes [descriptor] and explains why it couldn't. */
        private fun createRenderer(descriptor: ParcelFileDescriptor): PdfRenderer = try {
            PdfRenderer(descriptor)
        } catch (e: SecurityException) {
            descriptor.close()
            throw PdfOpenException(PdfOpenException.Reason.Password, e)
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }

        private fun copyToCache(context: Context, uri: Uri): File {
            val copy = File(context.cacheDir, TEMP_PREFIX + UUID.randomUUID() + ".pdf")
            try {
                val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                input.use { from -> copy.outputStream().use { to -> from.copyTo(to) } }
            } catch (e: Exception) {
                copy.delete()
                throw PdfOpenException(PdfOpenException.Reason.Damaged, e)
            }
            return copy
        }
    }
}
