@file:OptIn(UnstableApi::class)

package app.shadowamp.nas

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.shadowamp.BuildConfig
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Sends phone files to the normal reader and NAS files (qnap://) through the NAS download, with a cache. */
class RoutingDataSource(private val local: DataSource, private val nas: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        local.addTransferListener(transferListener)
        nas.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        // On the watch, songs stored on the phone (content://) also come through the phone.
        val viaNas = dataSpec.uri.scheme == Nas.SCHEME || (BuildConfig.IS_WATCH && dataSpec.uri.scheme == "content")
        val ds = if (viaNas) nas else local
        current = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: throw IllegalStateException("Not open")

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

/** NAS songs straight from the NAS, or on the watch through the phone (see WatchLink). */
class NasUpstream(private val ctx: Context, private val direct: DataSource) : DataSource {
    private val phone = app.shadowamp.PhoneStreamDataSource(ctx)
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        direct.addTransferListener(transferListener)
        phone.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (app.shadowamp.WatchLink.streamViaPhone(ctx, dataSpec.uri)) phone else direct
        current = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: throw IllegalStateException("Not open")

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

/** Server songs: over the web for QNAP and WebDAV, or straight over file sharing for SMB. */
class NasDirect(private val ctx: Context, private val http: DataSource, private val smb: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        http.addTransferListener(transferListener)
        smb.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (Nas.settings(ctx)?.kind == Nas.KIND_SMB) smb else http
        current = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: throw IllegalStateException("Not open")

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

/** Reads a song from an SMB share, from any position (for seeking). */
class SmbDataSource(private val ctx: Context) : BaseDataSource(true) {
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var left = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val path = dataSpec.uri.path ?: throw IOException("Bad server address")
        val (stream, length) = try {
            Nas.smbOpen(ctx, path, dataSpec.position)
        } catch (e: IOException) {
            Nas.recheckRoute()
            throw e
        }
        input = stream
        if (dataSpec.position > length) {
            runCatching { stream.close() }
            input = null
            throw IOException("Read past the end of the file")
        }
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else length - dataSpec.position
        opened = true
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left <= 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: throw IOException("Not open")
        val n = stream.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            input?.close()
        } finally {
            input = null
            uri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}

object NasCache {
    @Volatile private var cache: SimpleCache? = null

    /** Recently played NAS music is kept (1 GB on the phone, 4 GB on the watch), so replays don't use data. */
    @Synchronized
    fun get(ctx: Context): SimpleCache = cache ?: SimpleCache(
        File(ctx.cacheDir, "nas-audio-3").also {
            // Older versions could cache a web page in place of a song: remove those caches.
            File(ctx.cacheDir, "nas-audio").deleteRecursively()
            File(ctx.cacheDir, "nas-audio-2").deleteRecursively()
        },
        LeastRecentlyUsedCacheEvictor((if (BuildConfig.IS_WATCH) 4L else 1L) * 1024L * 1024L * 1024L),
        StandaloneDatabaseProvider(ctx.applicationContext)
    ).also { cache = it }

    /** A cache-filling reader, for saving songs for offline play. */
    fun writer(ctx: Context): CacheDataSource {
        val app = ctx.applicationContext
        val http = OkHttpDataSource.Factory(Nas.callFactory(app)).setContentTypePredicate(Nas::isSongContentType)
        val resolving = ResolvingDataSource.Factory(http) { spec -> Nas.resolve(app, spec) }
        val upstream = DataSource.Factory { NasUpstream(app, NasDirect(app, resolving.createDataSource(), SmbDataSource(app))) }
        return CacheDataSource.Factory().setCache(get(app)).setUpstreamDataSourceFactory(upstream).createDataSource()
    }

    fun factory(ctx: Context): DataSource.Factory {
        val app = ctx.applicationContext
        val http = OkHttpDataSource.Factory(Nas.callFactory(app)).setContentTypePredicate(Nas::isSongContentType)
        val resolving = ResolvingDataSource.Factory(http) { spec -> Nas.resolve(app, spec) }
        val nasFactory = CacheDataSource.Factory()
            .setCache(get(app))
            .setUpstreamDataSourceFactory { NasUpstream(app, NasDirect(app, resolving.createDataSource(), SmbDataSource(app))) }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val localFactory = DefaultDataSource.Factory(app)
        return DataSource.Factory { RoutingDataSource(localFactory.createDataSource(), nasFactory.createDataSource()) }
    }
}
