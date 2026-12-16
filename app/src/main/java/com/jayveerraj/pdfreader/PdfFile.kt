package com.jayveerraj.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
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

object PdfSupport {
    /**
     * Whether the built-in renderer can open password-protected PDFs and search text: Android 15 and
     * newer, or Android 12 to 14 with a recent Google Play system update.
     */
    val advanced: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)
}

/** The parts of Android's PDF renderers the app uses. */
private interface Renderer {
    val pageCount: Int
    val canSearch: Boolean
    fun pageSize(index: Int): PageSize
    fun render(index: Int, bitmap: Bitmap)
    /** Each match of [query] on page [index], as one or more areas in PDF points. */
    fun search(index: Int, query: String): List<List<RectF>>
    fun close()
}

private open class PlatformRenderer(protected val renderer: PdfRenderer) : Renderer {
    override val pageCount get() = renderer.pageCount
    override val canSearch = false
    override fun pageSize(index: Int) = renderer.openPage(index).use { PageSize(it.width.coerceAtLeast(1), it.height.coerceAtLeast(1)) }
    override fun render(index: Int, bitmap: Bitmap) = renderer.openPage(index).use {
        it.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }
    override fun search(index: Int, query: String): List<List<RectF>> = emptyList()
    override fun close() = renderer.close()
}

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private class SearchablePlatformRenderer(renderer: PdfRenderer) : PlatformRenderer(renderer) {
    override val canSearch = true
    override fun search(index: Int, query: String) = renderer.openPage(index).use { page -> page.searchText(query).map { it.bounds } }
}

/** The renderer that a Google Play system update brings to Android 12 to 14. */
@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private class UpdatedRenderer(private val renderer: PdfRendererPreV) : Renderer {
    override val pageCount get() = renderer.pageCount
    override val canSearch = true
    override fun pageSize(index: Int) = renderer.openPage(index).use { PageSize(it.width.coerceAtLeast(1), it.height.coerceAtLeast(1)) }
    override fun render(index: Int, bitmap: Bitmap) = renderer.openPage(index).use {
        it.render(bitmap, null, null, RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build())
    }
    override fun search(index: Int, query: String) = renderer.openPage(index).use { page -> page.searchText(query).map { it.bounds } }
    override fun close() = renderer.close()
}

/**
 * An open PDF, drawn with Android's built-in PdfRenderer.
 * PdfRenderer can only do one thing at a time, so all its work runs on one private thread.
 */
class PdfFile private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: Renderer,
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
    val canSearch get() = renderer.canSearch

    fun cached(index: Int, width: Int): Bitmap? = cache.get(key(index, width))

    /** Draws page [index] [width] pixels wide, or returns null if the file was closed or memory ran out. */
    suspend fun render(index: Int, width: Int): Bitmap? = withContext(thread) {
        cache.get(key(index, width))?.let { return@withContext it }
        if (closed) return@withContext null
        try {
            val size = pageSizes[index]
            val bitmap = Bitmap.createBitmap(width, renderHeight(width, size.width, size.height), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            renderer.render(index, bitmap)
            cache.put(key(index, width), bitmap)
            bitmap
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        }
    }

    /** Each match of [query] on page [index], as one or more areas in PDF points. */
    suspend fun search(index: Int, query: String): List<List<RectF>> = withContext(thread) {
        if (closed) emptyList() else renderer.search(index, query)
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

        suspend fun open(context: Context, uri: Uri, password: String? = null): PdfFile {
            val executor = Executors.newSingleThreadExecutor()
            try {
                return withContext(executor.asCoroutineDispatcher()) { openOnThread(context, uri, password, executor) }
            } catch (e: Throwable) {
                executor.shutdown()
                if (e is PdfOpenException || e is CancellationException || e !is Exception) throw e
                throw PdfOpenException(PdfOpenException.Reason.Damaged, e)
            }
        }

        private fun openOnThread(context: Context, uri: Uri, password: String?, executor: ExecutorService): PdfFile {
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
                direct to createRenderer(direct, password)
            } catch (e: Exception) {
                if (isRegularFile || (e !is IOException && e !is IllegalArgumentException)) throw e
                // Some apps share a stream that can only be read from start to end, but PdfRenderer
                // needs to jump around in the file, so it reads from a private copy instead.
                val copy = copyToCache(context, uri)
                tempCopy = copy
                try {
                    val fromCopy = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                    fromCopy to createRenderer(fromCopy, password)
                } catch (e2: Exception) {
                    copy.delete()
                    throw e2
                }
            }
            try {
                val sizes = List(renderer.pageCount) { index -> renderer.pageSize(index) }
                if (sizes.isEmpty()) throw PdfOpenException(PdfOpenException.Reason.Damaged)
                return PdfFile(descriptor, renderer, executor, tempCopy, sizes)
            } catch (e: Exception) {
                renderer.close()
                descriptor.close()
                tempCopy?.delete()
                throw e as? PdfOpenException ?: PdfOpenException(PdfOpenException.Reason.Damaged, e)
            }
        }

        /**
         * Opens the renderer, or closes [descriptor] and explains why it couldn't. A SecurityException
         * means the file needs a password, or [password] was wrong.
         */
        private fun createRenderer(descriptor: ParcelFileDescriptor, password: String?): Renderer = try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                    val params = LoadParams.Builder().apply { if (password != null) setPassword(password) }.build()
                    SearchablePlatformRenderer(PdfRenderer(descriptor, params))
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> {
                    val params = LoadParams.Builder().apply { if (password != null) setPassword(password) }.build()
                    UpdatedRenderer(PdfRendererPreV(descriptor, params))
                }
                else -> PlatformRenderer(PdfRenderer(descriptor))
            }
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
