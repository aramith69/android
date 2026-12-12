@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp.nas

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.aramith.shadowamp.BuildConfig
import java.io.File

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
    private val phone = com.aramith.shadowamp.PhoneStreamDataSource(ctx)
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        direct.addTransferListener(transferListener)
        phone.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (com.aramith.shadowamp.WatchLink.streamViaPhone(ctx, dataSpec.uri)) phone else direct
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

object NasCache {
    @Volatile private var cache: SimpleCache? = null

    /** Recently played NAS music is kept (1 GB on the phone, 4 GB on the watch), so replays don't use data. */
    @Synchronized
    fun get(ctx: Context): SimpleCache = cache ?: SimpleCache(
        File(ctx.cacheDir, "nas-audio-3").also {
            // Older versions could cache a web page from an expired relay in place of a song: remove those caches.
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
        val upstream = DataSource.Factory { NasUpstream(app, resolving.createDataSource()) }
        return CacheDataSource.Factory().setCache(get(app)).setUpstreamDataSourceFactory(upstream).createDataSource()
    }

    fun factory(ctx: Context): DataSource.Factory {
        val app = ctx.applicationContext
        val http = OkHttpDataSource.Factory(Nas.callFactory(app)).setContentTypePredicate(Nas::isSongContentType)
        val resolving = ResolvingDataSource.Factory(http) { spec -> Nas.resolve(app, spec) }
        val nasFactory = CacheDataSource.Factory()
            .setCache(get(app))
            .setUpstreamDataSourceFactory { NasUpstream(app, resolving.createDataSource()) }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val localFactory = DefaultDataSource.Factory(app)
        return DataSource.Factory { RoutingDataSource(localFactory.createDataSource(), nasFactory.createDataSource()) }
    }
}
