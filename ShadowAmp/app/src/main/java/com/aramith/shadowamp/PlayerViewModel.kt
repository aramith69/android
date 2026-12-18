@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.annotation.OptIn
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.nas.Nas
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import com.aramith.shadowamp.nas.NasCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("shadowamp", Context.MODE_PRIVATE)
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null

    init {
        AudioFx.load(app)
    }

    // ---- Playback ----
    var isPlaying by mutableStateOf(false); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    var currentIndex by mutableIntStateOf(-1); private set
    var shuffle by mutableStateOf(prefs.getBoolean("shuffle", false)); private set
    var repeatMode by mutableIntStateOf(prefs.getInt("repeat", Player.REPEAT_MODE_ALL)); private set
    var kbps by mutableIntStateOf(0); private set
    var khz by mutableIntStateOf(0); private set
    var stereo by mutableStateOf(true); private set
    var showRemaining by mutableStateOf(false)
    var volume by mutableFloatStateOf(prefs.getFloat("volume", 0.8f)); private set

    // ---- Playlist ----
    val queue = mutableStateListOf<Track>()
    var selected by mutableStateOf(emptySet<String>()); private set
    var search by mutableStateOf("")

    // ---- Library ----
    val folders = mutableStateListOf<MusicFolder>()
    private var allTracks: List<Track> = emptyList()
    var libraryCount by mutableIntStateOf(0); private set
    var scanning by mutableStateOf(false); private set
    var scanDone by mutableIntStateOf(0); private set
    var scanTotal by mutableIntStateOf(0); private set
    var includeSubfolders by mutableStateOf(prefs.getBoolean("subfolders", true)); private set
    var skipShort by mutableStateOf(prefs.getBoolean("skipShort", true)); private set
    var scanMessage by mutableStateOf<String?>(null); private set
    var scanText by mutableStateOf(""); private set
    var playError by mutableStateOf<String?>(null); private set

    // ---- NAS (QNAP) ----
    var nasScreen by mutableStateOf<String?>(null)   // "login" or "browse"
    var nasBusy by mutableStateOf(false); private set
    var nasError by mutableStateOf<String?>(null); private set
    var nasProgress by mutableStateOf(""); private set
    var nasNeedCode by mutableStateOf(false); private set
    var nasCertPrompt by mutableStateOf<String?>(null); private set
    private var nasCertSha: String? = null
    var nasSignedIn by mutableStateOf(Nas.isSignedIn(app)); private set
    var nasLabel by mutableStateOf(Nas.activeLabel(app)); private set
    var nasPath by mutableStateOf<String?>(null); private set
    val nasEntries = mutableStateListOf<Nas.Entry>()
    var nasName by mutableStateOf(Nas.settings(app)?.name ?: "My NAS")
    var nasHost by mutableStateOf(Nas.settings(app)?.host ?: "")
    var nasRemote by mutableStateOf(Nas.settings(app)?.remote ?: "")
    var nasUser by mutableStateOf(Nas.settings(app)?.user ?: "")
    var nasPassword by mutableStateOf("")
    var nasPort by mutableStateOf("")
    var nasSsl by mutableStateOf(Nas.settings(app)?.ssl ?: true)
    var nasCode by mutableStateOf("")

    // ---- Away access through QNAP's SmartURL relay ----
    var nasHasRelay by mutableStateOf(Nas.hasRelay(app)); private set
    var relayMessage by mutableStateOf<String?>(null); private set
    var relayBusy by mutableStateOf(false); private set
    var nasSmartUrl by mutableStateOf(
        Nas.settings(app)?.remote?.substringBefore(".myqnapcloud.com", "")?.takeIf { it.isNotEmpty() }
            ?.let { "qlink.to/$it" } ?: "qlink.to/"
    )
    private var relayTried = ""

    // ---- Equalizer (mirrors AudioFx) ----
    var eqOn by mutableStateOf(AudioFx.eqOn); private set
    var eqAuto by mutableStateOf(AudioFx.autoPreamp); private set
    var preamp by mutableFloatStateOf(AudioFx.preampDb); private set
    val bands = mutableStateListOf<Float>().apply { addAll(AudioFx.bands.toList()) }
    var preset by mutableStateOf(prefs.getString("preset", "FLAT") ?: "FLAT"); private set
    var balance by mutableFloatStateOf(AudioFx.balance); private set
    var crossfade by mutableIntStateOf(AudioFx.crossfadeSec); private set
    var replayGain by mutableStateOf(AudioFx.replayGainOn); private set

    private var pollCount = 0

    // ---- Watch ----
    var watchStatus by mutableStateOf(""); private set
    var watchBusy by mutableStateOf(false); private set
    var fromPhoneAt by mutableLongStateOf(prefs.getLong("fromPhoneAt", 0L)); private set
    var offlineText by mutableStateOf(""); private set
    var detailsText by mutableStateOf(""); private set
    var detailsRunning by mutableStateOf(false); private set
    private var detailsJob: Job? = null
    var savedBytes by mutableLongStateOf(0L); private set
    private var offlineJob: Job? = null

    init {
        folders.addAll(Library.foldersFromJson(prefs.getString("folders", null)))
        allTracks = Library.loadTracks(app)
        libraryCount = enabledTracks().size
        restoreQueue()
        connect()
        viewModelScope.launch { WatchSync.updates.collect { reloadFromPhone() } }
        if (BuildConfig.IS_WATCH) {
            WatchNet.start(app)
            refreshSaved()
        } else {
            readSongDetails(auto = true)
            viewModelScope.launch {
                val names = withContext(Dispatchers.IO) { WatchSync.watches(ctx) }
                watchStatus = if (names.isEmpty()) "NO WATCH CONNECTED" else names.first().uppercase() + " · CONNECTED"
            }
        }
        viewModelScope.launch {
            while (isActive) {
                poll()
                delay(250)
            }
        }
    }

    private fun connect() {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.volume = volume
            c.shuffleModeEnabled = shuffle
            c.repeatMode = repeatMode
            if (c.mediaItemCount == 0 && queue.isNotEmpty()) {
                val idx = prefs.getInt("qIndex", 0).coerceIn(0, queue.size - 1)
                c.setMediaItems(queue.map { it.toItem() }, idx, prefs.getLong("qPos", 0L))
                c.prepare()
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    private fun poll() {
        val c = controller ?: return
        isPlaying = c.isPlaying
        positionMs = c.currentPosition.coerceAtLeast(0L)
        durationMs = c.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it }
        currentIndex = if (c.mediaItemCount == 0) -1 else c.currentMediaItemIndex
        shuffle = c.shuffleModeEnabled
        repeatMode = c.repeatMode

        val fmt = runCatching {
            c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.getTrackFormat(0)
        }.getOrNull()
        val track = queue.getOrNull(currentIndex)
        var br = fmt?.let { if (it.bitrate > 0) it.bitrate else it.averageBitrate } ?: 0
        if (br <= 0 && track != null && durationMs > 0 && track.size > 0) br = (track.size * 8000 / durationMs).toInt()
        kbps = if (br > 0) br / 1000 else 0
        khz = fmt?.sampleRate?.takeIf { it > 0 }?.let { (it + 500) / 1000 } ?: 0
        stereo = (fmt?.channelCount ?: 2) != 1
        playError = c.playerError?.let { err ->
            val why = (err.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ') +
                (err.cause?.message?.let { " · " + it.take(80) } ?: "")).uppercase()
            if (track?.uri?.startsWith(Nas.SCHEME + ":") == true && Nas.needsSignIn) "NAS NEEDS A NEW 2-STEP CODE · LIBRARY › NAS FOLDER"
            else if (track?.uri?.startsWith(Nas.SCHEME + ":") == true) "NAS SONG FAILED: $why"
            else "CAN'T PLAY THIS FILE: $why"
        }

        // A NAS song's length becomes known once it plays: keep it.
        if (track != null && track.durationMs <= 0L && durationMs > 0L && c.playbackState == Player.STATE_READY) {
            applyUpdates(mapOf(track.uri to track.copy(durationMs = durationMs)))
        }

        if (++pollCount % 20 == 0) {
            saveQueuePosition()
            if (nasSignedIn) nasLabel = Nas.activeLabel(ctx)
        }
    }

    // ---- Transport ----
    fun play() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)
        c.play()
    }
    fun pause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else if (c.currentPosition > 0) play()
    }
    fun playPause() { if (isPlaying) controller?.pause() else play() }
    fun stop() { controller?.run { pause(); seekTo(0) } }
    fun previous() { controller?.run { if (hasPreviousMediaItem()) seekToPreviousMediaItem() else seekTo(0) } }
    fun next() { controller?.run { if (hasNextMediaItem()) seekToNextMediaItem() } }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    fun playIndex(i: Int) {
        val c = controller ?: return
        if (i !in 0 until c.mediaItemCount) return
        c.seekTo(i, 0)
        play()
    }
    fun toggleShuffle() {
        shuffle = !shuffle
        controller?.shuffleModeEnabled = shuffle
        prefs.edit().putBoolean("shuffle", shuffle).apply()
    }
    fun cycleRepeat() {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
            else -> Player.REPEAT_MODE_ALL
        }
        controller?.repeatMode = repeatMode
        prefs.edit().putInt("repeat", repeatMode).apply()
    }
    fun setVol(v: Float) {
        volume = v.coerceIn(0f, 1f)
        controller?.volume = volume
        prefs.edit().putFloat("volume", volume).apply()
    }

    // ---- Playlist editing ----
    fun toggleSelect(uri: String) {
        selected = if (uri in selected) selected - uri else selected + uri
    }
    fun selectAllOrNone() {
        selected = if (selected.isNotEmpty()) emptySet() else queue.map { it.uri }.toSet()
    }
    fun removeSelected() {
        if (selected.isEmpty()) return
        val c = controller
        for (i in queue.indices.reversed()) {
            if (queue[i].uri in selected) {
                queue.removeAt(i)
                if (c != null && i < c.mediaItemCount) c.removeMediaItem(i)
            }
        }
        selected = emptySet()
        saveQueue()
    }
    fun sortByTitle() = replaceQueue(queue.sortedBy { it.title.lowercase() })
    fun sortByArtist() = replaceQueue(queue.sortedWith(compareBy({ it.artist.lowercase() }, { it.folderSortKey })))
    fun sortByFolder() = replaceQueue(queue.sortedBy { it.folderSortKey })
    fun randomiseQueue() = replaceQueue(queue.shuffled())

    private fun replaceQueue(list: List<Track>) {
        val cur = queue.getOrNull(currentIndex)?.uri
        val pos = positionMs
        queue.clear()
        queue.addAll(list)
        val c = controller
        if (c != null) {
            if (list.isEmpty()) {
                c.clearMediaItems()
            } else {
                val idx = list.indexOfFirst { it.uri == cur }
                c.setMediaItems(list.map { it.toItem() }, if (idx >= 0) idx else 0, if (idx >= 0) pos else 0L)
                c.prepare()
            }
        }
        saveQueue()
    }

    fun totalTime(): String = Library.formatTime(queue.sumOf { it.durationMs.coerceAtLeast(0L) })

    fun saveM3u(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w ->
                    w.write("#EXTM3U\n")
                    for (t in queue) {
                        w.write("#EXTINF:${t.durationMs / 1000},${t.display}\n")
                        w.write("${t.fileName}\n")
                    }
                }
            }
        }
    }

    // ---- Library ----
    fun addFolder(uri: Uri) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (folders.any { it.uri == uri.toString() }) return
        val (name, path) = Library.describe(uri)
        folders.add(MusicFolder(uri.toString(), name, path, true, 0))
        saveFolders()
        rescan()
    }

    fun toggleFolder(i: Int) {
        val f = folders.getOrNull(i) ?: return
        folders[i] = f.copy(enabled = !f.enabled)
        saveFolders()
        if (!f.enabled && allTracks.none { it.folderUri == f.uri }) rescan() else applyLibrary()
    }

    fun removeFolder(i: Int) {
        val f = folders.getOrNull(i) ?: return
        runCatching {
            ctx.contentResolver.releasePersistableUriPermission(Uri.parse(f.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        folders.removeAt(i)
        allTracks = allTracks.filter { it.folderUri != f.uri }
        Library.saveTracks(ctx, allTracks)
        saveFolders()
        applyLibrary()
    }

    fun changeIncludeSubfolders(on: Boolean) {
        includeSubfolders = on
        prefs.edit().putBoolean("subfolders", on).apply()
    }

    fun changeSkipShort(on: Boolean) {
        skipShort = on
        prefs.edit().putBoolean("skipShort", on).apply()
    }

    fun rescan() {
        if (scanning) return
        scanning = true
        scanMessage = null
        scanText = ""
        scanDone = 0
        scanTotal = 0
        val targets = folders.filter { it.enabled }.toList()
        val recursive = includeSubfolders
        val skip = skipShort
        val previous = allTracks.associateBy { it.uri }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val failed = ArrayList<MusicFolder>()
                val failReasons = ArrayList<String>()
                val found = targets.mapNotNull { f ->
                    try {
                        val files = if (f.uri.startsWith(Nas.SCHEME + ":")) Nas.listAudio(ctx, Uri.parse(f.uri).path ?: "/", recursive) { dirs, songs ->
                            viewModelScope.launch { scanText = "SEARCHING ${f.name.uppercase()}… $dirs FOLDERS · $songs SONGS" }
                        }
                        else Library.listAudio(ctx, Uri.parse(f.uri), recursive)
                        f to files
                    } catch (e: Exception) {
                        failed.add(f)
                        failReasons.add("${f.name}: ${e.message ?: e.javaClass.simpleName}")
                        null
                    }
                }
                withContext(Dispatchers.Main) {
                    scanTotal = found.sumOf { it.second.size }
                    scanMessage = if (failed.isEmpty()) null
                    else "COULDN'T READ " + failReasons.joinToString(" / ").uppercase() + " · KEPT THE LAST LIST"
                }
                val tracks = ArrayList<Track>()
                // A folder we couldn't reach (NAS offline) keeps what it had last time.
                val failedUris = failed.map { it.uri }.toSet()
                tracks.addAll(allTracks.filter { it.folderUri in failedUris })
                var done = 0
                for ((folder, files) in found) {
                    for (file in files) {
                        val old = previous[file.uri]
                        val t = if (old != null && old.size == file.size && old.folderUri == folder.uri) old
                        else Library.readTrack(ctx, file, folder.uri)
                        if (!(skip && t.durationMs in 1 until 30_000)) tracks.add(t)
                        done++
                        if (done % 20 == 0) {
                            val d = done
                            withContext(Dispatchers.Main) { scanDone = d }
                        }
                    }
                }
                // Keep what was found earlier in folders that are switched off now.
                val off = folders.filter { !it.enabled }.map { it.uri }.toSet()
                tracks.addAll(allTracks.filter { it.folderUri in off })
                Library.saveTracks(ctx, tracks)
                tracks
            }
            allTracks = result
            scanDone = scanTotal
            scanning = false
            applyLibrary()
            readSongDetails(auto = true)
        }
    }

    private fun enabledTracks(): List<Track> {
        val on = folders.filter { it.enabled }.map { it.uri }
        return on.flatMap { u -> allTracks.filter { it.folderUri == u }.sortedBy { it.folderSortKey } }
    }

    private fun applyLibrary() {
        for (i in folders.indices) {
            val f = folders[i]
            folders[i] = f.copy(count = allTracks.count { it.folderUri == f.uri })
        }
        saveFolders()
        val tracks = enabledTracks()
        libraryCount = tracks.size
        selected = emptySet()
        replaceQueue(tracks)
    }

    private fun saveFolders() {
        prefs.edit().putString("folders", Library.foldersToJson(folders)).apply()
    }

    private fun saveQueue() {
        val arr = JSONArray()
        queue.forEach { arr.put(it.uri) }
        runCatching { java.io.File(ctx.filesDir, "queue.json").writeText(arr.toString()) }
        saveQueuePosition()
    }

    private fun saveQueuePosition() {
        if (currentIndex >= 0) prefs.edit().putInt("qIndex", currentIndex).putLong("qPos", positionMs).apply()
    }

    private fun restoreQueue() {
        val byUri = allTracks.associateBy { it.uri }
        val saved = runCatching {
            val arr = JSONArray(java.io.File(ctx.filesDir, "queue.json").readText())
            List(arr.length()) { arr.getString(it) }.mapNotNull { byUri[it] }
        }.getOrNull()
        queue.addAll(if (saved.isNullOrEmpty()) enabledTracks() else saved)
    }

    // ---- Song details for NAS music ----
    private fun onUnmeteredNetwork(): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }.getOrDefault(false)

    /**
     * Reads the real title, artist and length of NAS songs that don't have them yet, four at a time.
     * Runs by itself on Wi-Fi; the button starts or stops it.
     */
    fun readSongDetails(auto: Boolean = false) {
        if (detailsJob?.isActive == true) {
            if (!auto) {
                detailsJob?.cancel()
                detailsRunning = false
                detailsText = "STOPPED · TAP READ SONG DETAILS TO CARRY ON"
            }
            return
        }
        if (auto && (!onUnmeteredNetwork() || BuildConfig.IS_WATCH)) return
        // Songs the previous reader gave up on (-1) get one more try with the new one.
        val retryFailed = prefs.getInt("detailsVer", 0) < 3
        val todo = allTracks.filter {
            it.uri.startsWith(Nas.SCHEME + ":") && (it.durationMs == 0L || (retryFailed && it.durationMs < 0L))
        }
        if (todo.isEmpty()) {
            if (!auto) detailsText = "ALL SONG DETAILS READ"
            return
        }
        detailsText = "READING SONG DETAILS… 0 / ${todo.size}"
        detailsRunning = true
        detailsJob = viewModelScope.launch(Dispatchers.IO) {
            val updated = java.util.concurrent.ConcurrentHashMap<String, Track>()
            var done = 0
            var pending = HashMap<String, Track>()
            var misses = 0
            var unreachable = false
            for (chunk in todo.chunked(4)) {
                if (!isActive) break
                val results = chunk.map { t ->
                    async { runCatching { Library.readNasDetails(ctx, t) }.getOrElse { t.copy(durationMs = -1) } }
                }.map { it.await() }
                for (r in results) {
                    if (r == null) { misses++; continue }
                    misses = 0
                    updated[r.uri] = r; pending[r.uri] = r
                }
                // The NAS stopped answering: pause rather than mark songs as unreadable.
                if (misses >= 12) { unreachable = true; break }
                done += chunk.size
                val d = done
                withContext(Dispatchers.Main) { detailsText = "READING SONG DETAILS… $d / ${todo.size}" }
                if (d % 100 < 4 || d == todo.size) {
                    val batch = pending
                    pending = HashMap()
                    withContext(Dispatchers.Main) { applyUpdates(batch) }
                }
            }
            withContext(Dispatchers.Main) {
                applyUpdates(pending)
                val found = updated.values.count { it.durationMs > 0 }
                detailsText = if (unreachable) "PAUSED: CAN'T REACH THE NAS · READ $found SO FAR" else "READ DETAILS OF $found SONGS"
                if (done >= todo.size && !unreachable) prefs.edit().putInt("detailsVer", 3).apply()
                detailsRunning = false
            }
        }
    }

    /** Puts updated song details into the library and the playlist, and saves them. */
    private fun applyUpdates(m: Map<String, Track>) {
        if (m.isEmpty()) return
        allTracks = allTracks.map { m[it.uri] ?: it }
        for (i in queue.indices) m[queue[i].uri]?.let { queue[i] = it }
        val snapshot = allTracks
        viewModelScope.launch(Dispatchers.IO) { Library.saveTracks(ctx, snapshot) }
    }

    // ---- Away access ----
    fun openRelaySetup() {
        relayMessage = null
        relayTried = ""
        nasScreen = "relay"
    }

    /** The QNAP sign-in reached the NAS through the relay: check it and save it. */
    fun relayFound(base: String, force: Boolean = false) {
        if (relayBusy || (!force && base == relayTried)) return
        relayTried = base
        relayBusy = true
        relayMessage = "CHECKING THE RELAY…"
        val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(base) }.getOrNull()
        viewModelScope.launch {
            val err = withContext(Dispatchers.IO) { Nas.setRelay(ctx, base, cookies, nasSmartUrl) }
            relayBusy = false
            if (err == null) {
                nasHasRelay = true
                relayMessage = null
                nasError = null
                nasScreen = "browse"
                nasOpen(nasPath)
            } else {
                relayMessage = err
            }
        }
    }

    fun relayHint(msg: String) {
        relayMessage = msg
    }

    fun removeRelay() {
        Nas.clearRelay(ctx)
        nasHasRelay = false
    }

    // ---- Watch ----
    /** Phone: send NAS sign-in, folders, songs, playlist and EQ to the watch. */
    fun sendToWatch() {
        if (watchBusy) return
        watchBusy = true
        watchStatus = "SENDING…"
        saveQueue()
        viewModelScope.launch {
            watchStatus = withContext(Dispatchers.IO) { WatchSync.send(ctx) }
            watchBusy = false
        }
    }

    /** Watch: the phone sent new settings, so load them and start the playlist afresh. */
    private fun reloadFromPhone() {
        fromPhoneAt = prefs.getLong("fromPhoneAt", 0L)
        eqOn = AudioFx.eqOn; eqAuto = AudioFx.autoPreamp; preamp = AudioFx.preampDb
        for (i in 0 until 10) bands[i] = AudioFx.bands[i]
        balance = AudioFx.balance; crossfade = AudioFx.crossfadeSec; replayGain = AudioFx.replayGainOn
        preset = prefs.getString("preset", "FLAT") ?: "FLAT"
        includeSubfolders = prefs.getBoolean("subfolders", true)
        skipShort = prefs.getBoolean("skipShort", true)
        folders.clear()
        folders.addAll(Library.foldersFromJson(prefs.getString("folders", null)))
        allTracks = Library.loadTracks(ctx)
        libraryCount = enabledTracks().size
        nasSignedIn = Nas.isSignedIn(ctx)
        nasLabel = Nas.activeLabel(ctx)
        val byUri = allTracks.associateBy { it.uri }
        val saved = runCatching {
            val arr = JSONArray(java.io.File(ctx.filesDir, "queue.json").readText())
            List(arr.length()) { arr.getString(it) }.mapNotNull { byUri[it] }
        }.getOrNull()
        replaceQueue(if (saved.isNullOrEmpty()) enabledTracks() else saved)
        controller?.let {
            it.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
            it.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_ALL)
        }
    }

    /** Watch: download every NAS song in the playlist so it plays without signal. Tap again to stop. */
    fun saveOffline() {
        if (offlineJob?.isActive == true) {
            offlineJob?.cancel()
            offlineText = "STOPPED"
            return
        }
        val items = queue.filter { it.uri.startsWith(Nas.SCHEME + ":") }
        if (items.isEmpty()) {
            offlineText = "NO NAS SONGS IN THE PLAYLIST"
            return
        }
        offlineJob = viewModelScope.launch(Dispatchers.IO) {
            val source = NasCache.writer(ctx)
            var done = 0
            for ((i, t) in items.withIndex()) {
                if (!isActive) break
                withContext(Dispatchers.Main) { offlineText = "SAVING ${i + 1} / ${items.size} · TAP TO STOP" }
                val ok = runCatching { CacheWriter(source, DataSpec(Uri.parse(t.uri)), null, null).cache() }.isSuccess
                if (ok) done++
                if (i % 5 == 0) withContext(Dispatchers.Main) { refreshSaved() }
            }
            withContext(Dispatchers.Main) {
                offlineText = "SAVED $done OF ${items.size} SONGS"
                refreshSaved()
            }
        }
    }

    private fun refreshSaved() {
        savedBytes = runCatching { NasCache.get(ctx).cacheSpace }.getOrDefault(0L)
    }

    // ---- NAS ----
    fun openNas() {
        nasError = null
        if (Nas.needsSignIn) {
            nasNeedCode = true
            nasError = "The NAS ended the session. Enter your password and a new 2-step code."
            nasScreen = "login"
        } else if (Nas.isSignedIn(ctx)) {
            nasScreen = "browse"
            nasOpen(null)
        } else {
            nasScreen = "login"
        }
    }

    fun nasLogin() {
        if (nasBusy) return
        nasBusy = true
        nasError = null
        val trust = nasCertSha
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                Nas.login(ctx, nasName, nasHost, nasRemote, nasPort, nasSsl, nasUser, nasPassword, nasCode, trust) { msg ->
                    viewModelScope.launch { nasProgress = msg }
                }
            }
            nasBusy = false
            nasProgress = ""
            when (r) {
                is Nas.LoginResult.Ok -> {
                    nasPassword = ""
                    nasCode = ""
                    nasNeedCode = false
                    nasCertPrompt = null
                    nasSignedIn = true
                    nasLabel = Nas.activeLabel(ctx)
                    nasScreen = "browse"
                    nasOpen(null)
                }
                is Nas.LoginResult.Need2sv -> {
                    nasNeedCode = true
                    nasError = "Enter the 6-digit code from your authenticator app."
                }
                is Nas.LoginResult.Untrusted -> {
                    nasCertSha = r.sha256
                    nasCertPrompt = r.fingerprint
                }
                is Nas.LoginResult.Failed -> nasError = r.message
            }
        }
    }

    /** The person checked the NAS's own certificate and wants to trust it. */
    fun nasTrustCertificate() {
        nasCertPrompt = null
        nasLogin()
    }

    fun nasOpen(path: String?) {
        nasBusy = true
        nasError = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { if (path == null) Nas.shares(ctx) else Nas.list(ctx, path).filter { it.isFolder } }
            }
            nasBusy = false
            result.onSuccess {
                nasPath = path
                nasEntries.clear()
                nasEntries.addAll(it)
            }.onFailure {
                nasError = it.message ?: "Couldn't reach the NAS."
            }
        }
    }

    fun nasUp() {
        val p = nasPath ?: run { nasScreen = null; return }
        val parent = p.substringBeforeLast('/', "")
        nasOpen(if (parent.isEmpty()) null else parent)
    }

    fun nasUseFolder() {
        val p = nasPath ?: return
        val uri = Nas.folderUri(p)
        nasScreen = null
        if (folders.any { it.uri == uri }) return
        val (name, path) = Library.describe(Uri.parse(uri))
        folders.add(MusicFolder(uri, name, path, true, 0))
        saveFolders()
        rescan()
    }

    fun nasSignOut() {
        Nas.signOut(ctx)
        nasSignedIn = false
        nasScreen = "login"
    }

    // ---- Equalizer ----
    private fun fxChanged() {
        AudioFx.changed()
        AudioFx.save(ctx)
    }

    fun toggleEq() { eqOn = !eqOn; AudioFx.eqOn = eqOn; fxChanged() }
    fun toggleAuto() { eqAuto = !eqAuto; AudioFx.autoPreamp = eqAuto; fxChanged() }
    fun setPreampDb(v: Float) { preamp = v; AudioFx.preampDb = v; fxChanged() }
    fun setBand(i: Int, v: Float) {
        bands[i] = v
        AudioFx.bands = bands.toFloatArray()
        rememberPreset("")
        fxChanged()
    }
    fun applyPreset(name: String) {
        val values = PRESETS[name] ?: return
        for (i in 0 until 10) bands[i] = values[i]
        AudioFx.bands = values.copyOf()
        rememberPreset(name)
        fxChanged()
    }
    fun resetEq() {
        setPreampDb(0f)
        applyPreset("FLAT")
    }
    private fun rememberPreset(name: String) {
        preset = name
        prefs.edit().putString("preset", name).apply()
    }
    fun setBalanceValue(v: Float) {
        val snapped = if (kotlin.math.abs(v) < 0.06f) 0f else v.coerceIn(-1f, 1f)
        balance = snapped; AudioFx.balance = snapped; fxChanged()
    }
    fun setCrossfadeSec(s: Int) { crossfade = s; AudioFx.crossfadeSec = s; fxChanged() }
    fun toggleReplayGain() { replayGain = !replayGain; AudioFx.replayGainOn = replayGain; fxChanged() }

    override fun onCleared() {
        saveQueuePosition()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onCleared()
    }

    companion object {
        val PRESETS: Map<String, FloatArray> = linkedMapOf(
            "FLAT" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "ROCK" to floatArrayOf(5f, 3f, -2f, -4f, -1f, 2f, 5f, 6f, 6f, 6f),
            "POP" to floatArrayOf(-1f, 3f, 5f, 6f, 4f, 0f, -1f, -1f, -1f, -1f),
            "BASS BOOST" to floatArrayOf(8f, 7f, 5f, 2f, 0f, -1f, -1f, 0f, 0f, 0f),
            "VOCAL" to floatArrayOf(-3f, -2f, 0f, 3f, 6f, 6f, 4f, 1f, 0f, -2f),
            "CLASSICAL" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, -4f, -4f, -4f, -6f),
            "DANCE" to floatArrayOf(7f, 5f, 2f, 0f, 0f, -3f, -4f, -4f, 0f, 0f),
            "CLUB" to floatArrayOf(0f, 0f, 6f, 4f, 4f, 4f, 2f, 0f, 0f, 0f),
            "TECHNO" to floatArrayOf(6f, 5f, 0f, -4f, -3f, 0f, 6f, 7f, 7f, 6f)
        )
    }
}

private fun Track.toItem(): MediaItem = MediaItem.Builder()
    .setMediaId(uri)
    .setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist.ifBlank { null })
            .setDisplayTitle(display)
            .setExtras(android.os.Bundle().apply { if (durationMs > 0) putLong("dur", durationMs) })
            .build()
    )
    .build()
