package com.vargon.weirdstreamer

import okhttp3.RequestBody.Companion.toRequestBody
import com.vargon.weirdstreamer.repository.normalizedServerUrl
import android.app.Application
import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.vargon.weirdstreamer.api.ThumbnailUpdateListener
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.ui.components.PLAYLIST_HEADING
import com.vargon.weirdstreamer.ui.components.PLAYLIST_ROW
import com.vargon.weirdstreamer.api.models.LibraryFile
import com.vargon.weirdstreamer.api.models.Playback
import com.vargon.weirdstreamer.api.models.SyncedPlayback
import com.vargon.weirdstreamer.downloads.DownloadAhead
import com.vargon.weirdstreamer.downloads.DownloadStore
import com.vargon.weirdstreamer.downloads.LocalProgress
import com.vargon.weirdstreamer.api.models.LibraryListing
import com.vargon.weirdstreamer.api.models.TitleDetail
import com.vargon.weirdstreamer.api.models.TrickplayInfo
import com.vargon.weirdstreamer.repository.FileItem
import com.vargon.weirdstreamer.repository.MediaRepository
import com.vargon.weirdstreamer.repository.MediaSource
import com.vargon.weirdstreamer.repository.ServerRepository
import com.vargon.weirdstreamer.repository.ServerSourceProvider
import com.vargon.weirdstreamer.repository.SmbSourceProvider
import com.vargon.weirdstreamer.repository.SourceProvider
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.ArrayDeque
import java.util.Properties

enum class ContentFilter {
    ALL, IMAGE, VIDEO, AUDIO, PDF
}

class MediaViewModel(application: Application) : AndroidViewModel(application) {
    val credentialManager = CredentialManager(application)
    /** The PINs that guard this device's server accounts (Settings › Account). */
    val pins = AccountPins.get(application)

    val baseContext: CIFSContext by lazy {
        val props = Properties().apply {
            setProperty("jcifs.smb.client.minVersion", "SMB202")
            setProperty("jcifs.smb.client.maxVersion", "SMB311")
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
            setProperty("jcifs.netbios.cachePolicy", "0")
            setProperty("jcifs.smb.client.responseTimeout", "60000")
            setProperty("jcifs.smb.client.soTimeout", "65000")
            setProperty("jcifs.smb.client.connTimeout", "10000")
            setProperty("jcifs.smb.client.sessionLimit", "200")
            setProperty("jcifs.smb.client.listCount", "1000")
            setProperty("jcifs.smb.client.maxBufSize", "1048576")
            setProperty("jcifs.smb.client.transactionBuffer", "1048576")
            setProperty("jcifs.smb.client.rcvBufSize", "1048576")
            setProperty("jcifs.smb.client.sndBufSize", "1048576")
            setProperty("jcifs.smb.client.signingEnforced", "false")
            setProperty("jcifs.smb.client.useBatching", "true")
            // Set static hostname to avoid network lookup during BaseContext init
            setProperty("jcifs.netbios.hostname", "WeirdStreamer")
        }
        BaseContext(PropertyConfiguration(props))
    }

    // Abstract source providers - pass baseContext as a lambda to avoid main-thread init. Their
    // order is the source list's and the Add Source dialog's (whose first is the default).
    val sourceProviders: List<SourceProvider> = listOf(
        ServerSourceProvider(credentialManager),
        SmbSourceProvider({ baseContext }, credentialManager)
    )

    var fileList by mutableStateOf<List<FileItem>>(emptyList())
        private set

    private var _sortedFileList by mutableStateOf<List<FileItem>>(emptyList())
    val sortedFileList: List<FileItem>
        get() = _sortedFileList

    private suspend fun updateSortedList() {
        val currentFiles = fileList
        val currentFilter = contentFilter
        val sorted = withContext(Dispatchers.Default) {
            val filtered = when (currentFilter) {
                ContentFilter.ALL -> currentFiles
                ContentFilter.IMAGE -> currentFiles.filter { it.isDirectory || isImage(it.path) }
                ContentFilter.VIDEO -> currentFiles.filter { it.isDirectory || isVideo(it) }
                ContentFilter.AUDIO -> currentFiles.filter { it.isDirectory || it.type == "audio" } // the server's (SMB shares: none)
                ContentFilter.PDF -> currentFiles.filter { it.isDirectory || isPdf(it.path) }
            }

            filtered.sortedWith { item1, item2 ->
                when {
                    item1.path == "UP" -> -1
                    item2.path == "UP" -> 1
                    item1.isDirectory && !item2.isDirectory -> -1
                    !item1.isDirectory && item2.isDirectory -> 1
                    else -> naturalCompare(item1.name, item2.name)
                }
            }
        }
        _sortedFileList = sorted
    }

    var currentSource by mutableStateOf<MediaSource?>(null)
        private set

    var currentPath by mutableStateOf("")
        private set

    var currentPathDisplayName by mutableStateOf<String?>(null)

    var isLoading by mutableStateOf(false)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    /** The error is that the server couldn't be reached (no connection, or it's down): the phone shows its downloads. */
    var errorOffline by mutableStateOf(false)
        private set

    /** Whether a server's front page is showing (every library's rows; not a library or folder). */
    val atFrontPage: Boolean
        get() = serverRepository?.let { !isLibraryView && it.getParentPath(currentPath) == null } == true

    var authRequiredSource by mutableStateOf<MediaSource?>(null)
        private set

    var showHiddenFiles by mutableStateOf(credentialManager.getShowHiddenFiles())
    var rewindOnResume by mutableStateOf(credentialManager.getRewindOnResume())
    /** The display follows the video (DisplayMatch): its frame rate, and a reset after HDR. */
    var matchDisplay by mutableStateOf(credentialManager.getMatchDisplay())
        private set
    /** The TV player's start delays (off by default): whether each is on, and its seconds (3 by default). */
    var switchStartDelayOn by mutableStateOf(credentialManager.getSwitchStartDelayOn())
        private set
    var switchStartDelaySeconds by mutableStateOf(credentialManager.getSwitchStartDelay())
        private set
    var hdrStartDelayOn by mutableStateOf(credentialManager.getHdrStartDelayOn())
        private set
    var hdrStartDelaySeconds by mutableStateOf(credentialManager.getHdrStartDelay())
        private set
    /** Seconds the TV player waits, paused, at a video's start while the display changes its mode for it (0: none). */
    val switchStartDelay: Int get() = if (switchStartDelayOn) switchStartDelaySeconds else 0
    /** Seconds the TV player waits, paused, at an HDR or Dolby Vision video's start while the TV goes into HDR (0: none). */
    val hdrStartDelay: Int get() = if (hdrStartDelayOn) hdrStartDelaySeconds else 0

    /** Where a slow connection gets a smaller stream by itself (Bandwidth.kt). */
    var adjustBandwidth by mutableStateOf(com.vargon.weirdstreamer.ui.components.AdjustBandwidth.of(credentialManager.getAdjustBandwidth()))
        private set

    fun updateAdjustBandwidth(choice: com.vargon.weirdstreamer.ui.components.AdjustBandwidth) {
        adjustBandwidth = choice
        credentialManager.setAdjustBandwidth(choice.id)
    }

    /** The Guide marks a show watched when it plays to its end on the channel you're watching (off by default). */
    var guideMarksWatched by mutableStateOf(credentialManager.getGuideMarksWatched())
        private set

    fun updateGuideMarksWatched(on: Boolean) {
        guideMarksWatched = on
        credentialManager.setGuideMarksWatched(on)
    }

    val screensaver by lazy {
        com.vargon.weirdstreamer.ui.components.ScreensaverModel(credentialManager,
            getApplication<android.app.Application>().packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
    }

    /** Title pages play their theme music (ThemeMusic.kt), at this volume: "low", "medium" or "high". */
    var themeMusic by mutableStateOf(credentialManager.getThemeMusic())
        private set
    var themeVolume by mutableStateOf(credentialManager.getThemeVolume())
        private set

    fun updateThemeMusic(on: Boolean) {
        themeMusic = on
        credentialManager.setThemeMusic(on)
    }

    fun updateThemeVolume(level: String) {
        themeVolume = level
        credentialManager.setThemeVolume(level)
    }

    var contentFilter by mutableStateOf(ContentFilter.ALL)
        private set

    var supportsThumbnailRegeneration by mutableStateOf(false)
        private set

    // Used to trigger UI updates when auth status changes (login/logout)
    var authStateRefreshTrigger by mutableIntStateOf(0)
        private set

    private var viewModeMap by mutableStateOf(mapOf<String, Boolean>())

    private val currentViewModeKey: String
        get() {
            val source = currentSource
            return when {
                source == null -> "__source_selection_view__"
                else -> "${source.typeId}_${source.serverAddress}_${currentPath}_view"
            }
        }

    // Read during composition, so avoid hitting EncryptedSharedPreferences more than once per key.
    private val gridViewPrefCache = HashMap<String, Boolean>()

    val isGridView: Boolean
        get() {
            val key = currentViewModeKey
            return viewModeMap[key] ?: gridViewPrefCache.getOrPut(key) { credentialManager.isGridView(key) }
        }

    var selectedVideoPath by mutableStateOf<String?>(null)
        private set

    var selectedImagePath by mutableStateOf<String?>(null)
        private set

    var selectedPdfPath by mutableStateOf<String?>(null)
        private set

    var downloadProgress by mutableStateOf<Float?>(null)
        private set

    private var currentRepository: MediaRepository? = null
    
    private var thumbnailListener: ThumbnailUpdateListener? = null
    private var thumbnailListenerJob: Job? = null

    private val selectionMap = mutableStateMapOf<String, String>()

    // Metadata fetching state to avoid redundant calls
    private val metadataJobs = mutableMapOf<String, Job>()
    private val metadataUnavailablePaths = mutableSetOf<String>()
    private val metadataPermits = Semaphore(METADATA_CONCURRENCY)

    // Per-item updates (metadata, SSE thumbnails) are batched so the list is replaced at most
    // once per flush instead of once per response. Sort order never depends on these fields.
    private val pendingItemUpdates = LinkedHashMap<String, (FileItem) -> FileItem>()
    private var itemUpdateFlushJob: Job? = null

    // Natural sort helper function
    private fun naturalCompare(s1: String, s2: String): Int {
        var i = 0
        var j = 0
        while (i < s1.length && j < s2.length) {
            val c1 = s1[i]
            val c2 = s2[j]

            if (c1.isDigit() && c2.isDigit()) {
                var v1 = 0L
                while (i < s1.length && s1[i].isDigit()) {
                    v1 = v1 * 10 + (s1[i] - '0')
                    i++
                }
                var v2 = 0L
                while (j < s2.length && s2[j].isDigit()) {
                    v2 = v2 * 10 + (s2[j] - '0')
                    j++
                }
                if (v1 != v2) return v1.compareTo(v2)
            } else {
                val res = c1.lowercaseChar().compareTo(c2.lowercaseChar())
                if (res != 0) return res
                i++
                j++
            }
        }
        return s1.length - s2.length
    }

    // ---- Library view: movie/tv libraries as titles instead of folders (server sources) ----

    /** "movie" or "tv" when the current folder is in a library with a type. */
    var libraryType by mutableStateOf<String?>(null)
        private set
    var libraryListing by mutableStateOf<LibraryListing?>(null)
        private set
    var libraryLoading by mutableStateOf(false)
        private set
    var libraryError by mutableStateOf<String?>(null)
        private set
    /** The title page being shown, if any. */
    var openTitle by mutableStateOf<TitleDetail?>(null)
        private set
    var titleLoading by mutableStateOf(false)
        private set
    /**
     * Set by the view toggle so the newly shown view leaves focus on the toolbar; cleared by
     * navigation, after which views take focus as usual.
     */
    var toolbarKeepsFocus = false
        private set
    /** Where the poster grid was when a title was opened, to restore it on the way back. */
    var libraryReturn: LibraryReturn? = null

    private var libraryModeMap by mutableStateOf(mapOf<String, Boolean>())
    private val libraryModeCache = HashMap<String, Boolean>()
    // Files of the title being played from, so the player can find the item and its neighbours
    private var playbackQueue: List<FileItem> = emptyList()

    /**
     * The WeirdStreamer server being browsed, if any (for its admin settings). None on the source
     * list, though the last one opened is kept behind it.
     */
    val connectedServer: ServerRepository?
        get() = serverRepository?.takeIf { currentSource != null }

    private val serverRepository: ServerRepository?
        get() = currentRepository as? ServerRepository

    val currentLibraryId: String?
        get() = if (libraryType != null) serverRepository?.libraryIdOf(currentPath) else null

    private val libraryModeKey: String
        get() = "${currentSource?.serverAddress}|${currentLibraryId}"

    /** A server's top level: its libraries (or shares), never files, so no content filter. */
    val isServerRoot: Boolean
        get() = currentSource != null && currentRepository?.getParentPath(currentPath) == null

    /** Whether the current library is shown as titles (Library view) rather than folders. */
    val isLibraryView: Boolean
        get() {
            if (libraryType == null || inUnmatchedFolder) return false
            val key = libraryModeKey
            return libraryModeMap[key] ?: libraryModeCache.getOrPut(key) { credentialManager.isLibraryMode(key) }
        }

    private fun setLibraryMode(enabled: Boolean) {
        val key = libraryModeKey
        libraryModeMap = libraryModeMap + (key to enabled)
        credentialManager.setLibraryMode(key, enabled)
    }

    private fun setGridView(grid: Boolean) {
        val key = currentViewModeKey
        viewModeMap = viewModeMap + (key to grid)
        credentialManager.setGridView(key, grid)
    }

    // ---- Collections: a movie library's Library view can show the collections admins made, or
    // TMDB's (film series), instead of its posters ----

    private var subViewMap by mutableStateOf(mapOf<String, String>())

    /** What Library view shows in a movie library: "posters", "collections" or "tmdb". */
    private val librarySubView: String
        get() {
            if (!isLibraryView || libraryType != "movie") return "posters"
            val key = libraryModeKey
            return subViewMap[key] ?: credentialManager.librarySubView(key).also { subViewMap = subViewMap + (key to it) }
        }

    private fun setLibrarySubView(mode: String) {
        val key = libraryModeKey
        subViewMap = subViewMap + (key to mode)
        credentialManager.setLibrarySubView(key, mode)
    }

    /** Library view shows the collections admins made. */
    val isUserCollectionsView: Boolean get() = librarySubView == "collections"

    /** Library view shows TMDB's collections (film series). */
    val isCollectionsView: Boolean get() = librarySubView == "tmdb"

    /** The TMDB collection page shown, if any; a title opened from it shows over it. */
    var openCollection by mutableStateOf<com.vargon.weirdstreamer.api.models.CollectionDetail?>(null)
        private set

    fun openLibraryCollection(id: Int) {
        screenScroll.remove("tmdb:$id")
        collectionTitleReturn = null
        toolbarKeepsFocus = false
        val repo = serverRepository ?: return
        val libraryId = currentLibraryId ?: return
        viewModelScope.launch {
            titleLoading = true
            val result = repo.libraryCollection(libraryId, id)
            openCollection = result.getOrNull()
            if (result.isFailure) libraryError = result.exceptionOrNull()?.localizedMessage
            titleLoading = false
        }
    }

    /** The made collection page shown, if any; a title opened from it shows over it. */
    var openUserCollection by mutableStateOf<com.vargon.weirdstreamer.api.models.UserCollectionDetail?>(null)
        private set

    fun openUserCollection(id: Long) {
        screenScroll.remove("collection:$id")
        collectionTitleReturn = null
        toolbarKeepsFocus = false
        val api = serverRepository?.api ?: return
        val libraryId = currentLibraryId ?: return
        viewModelScope.launch {
            val (got, err) = com.vargon.weirdstreamer.ui.components.attempt { api.getUserCollection(libraryId, id) }
            if (got != null) openUserCollection = got else libraryError = err
        }
    }

    fun closeUserCollection() {
        openUserCollection = null
    }

    /** Admins can make and change collections (in a movie library). */
    val canEditCollections: Boolean
        get() = libraryType == "movie" && serverRepository?.signedInAs()?.second == true

    /** The last change to a collection failed: its reason, for the screen to show. */
    var collectionError by mutableStateOf<String?>(null)

    private fun titlesJson(titles: Collection<com.vargon.weirdstreamer.api.models.CollectionTitle>) = com.google.gson.JsonArray().apply {
        titles.forEach { t -> add(com.google.gson.JsonObject().apply { addProperty("kind", t.kind); addProperty("tmdb_id", t.tmdbId) }) }
    }

    /** Makes a collection with these titles; [open] shows its page after. */
    fun createUserCollection(name: String, description: String, titles: Collection<com.vargon.weirdstreamer.api.models.CollectionTitle>,
                             open: Boolean = true, sort: String = "released") {
        val api = serverRepository?.api ?: return
        val libraryId = currentLibraryId ?: return
        val body = com.google.gson.JsonObject().apply {
            addProperty("lib", libraryId); addProperty("name", name); addProperty("description", description)
            addProperty("sort", sort)
            add("titles", titlesJson(titles))
        }
        viewModelScope.launch {
            val (got, err) = com.vargon.weirdstreamer.ui.components.attempt { api.createUserCollection(body) }
            collectionError = err
            if (got != null) {
                if (open) openUserCollection = got
                reloadLibraryListing()
            }
        }
    }

    /** Changes a collection: its name and description when given, and adds and removes titles. */
    fun updateUserCollection(id: Long, name: String? = null, description: String? = null, sort: String? = null,
                             add: Collection<com.vargon.weirdstreamer.api.models.CollectionTitle> = emptyList(),
                             remove: Collection<com.vargon.weirdstreamer.api.models.CollectionTitle> = emptyList()) {
        val api = serverRepository?.api ?: return
        val libraryId = currentLibraryId ?: return
        val body = com.google.gson.JsonObject().apply {
            addProperty("lib", libraryId); addProperty("id", id)
            name?.let { addProperty("name", it) }
            description?.let { addProperty("description", it) }
            sort?.let { addProperty("sort", it) }
            if (add.isNotEmpty()) add("add", titlesJson(add))
            if (remove.isNotEmpty()) add("remove", titlesJson(remove))
        }
        viewModelScope.launch {
            val (got, err) = com.vargon.weirdstreamer.ui.components.attempt { api.updateUserCollection(body) }
            collectionError = err
            if (got != null) {
                if (openUserCollection?.id == got.id) openUserCollection = got
                reloadLibraryListing()
            }
        }
    }

    fun deleteUserCollection(id: Long) {
        val api = serverRepository?.api ?: return
        val libraryId = currentLibraryId ?: return
        viewModelScope.launch {
            val (_, err) = com.vargon.weirdstreamer.ui.components.attempt { api.deleteUserCollection(libraryId, id) }
            collectionError = err
            if (err == null) {
                if (openUserCollection?.id == id) openUserCollection = null
                reloadLibraryListing()
            }
        }
    }

    /** The library's listing again, quietly (its collections changed). */
    private suspend fun reloadLibraryListing() {
        val repo = serverRepository ?: return
        val libraryId = currentLibraryId ?: return
        repo.library(libraryId).getOrNull()?.let { if (libraryListing?.libraryId == it.libraryId) libraryListing = it }
    }

    fun closeCollection() {
        openCollection = null
    }

    /** TV: the collection last opened and the title last opened from one, focused again on the way back. */
    var collectionReturn: Int? = null
    var userCollectionReturn: Long? = null
    var collectionTitleReturn: Int? = null

    /** Cycles list -> grid -> library (movie/tv libraries only) -> collections -> TMDB collections (movie libraries) -> list. */
    fun toggleViewMode() {
        toolbarKeepsFocus = true
        when {
            isLibraryView && libraryType == "movie" && librarySubView != "tmdb" -> {
                setLibrarySubView(if (librarySubView == "posters") "collections" else "tmdb")
                openTitle = null
                openUserCollection = null
            }
            isLibraryView -> {
                if (libraryType == "movie") setLibrarySubView("posters")
                closeMusic()
                openCollection = null
                openUserCollection = null
                setLibraryMode(false)
                setGridView(false)
            }
            !isGridView -> setGridView(true)
            libraryType != null -> {
                unmatchedFolder = null
                setLibraryMode(true)
                loadLibrary()
            }
            else -> setGridView(false)
        }
        loadContinueWatching()
    }

    // ---- Music libraries (docs/MUSIC.md): Library view is the music views, kept in their own model ----

    /** A music library's views, while Library view shows one. */
    var music by mutableStateOf<com.vargon.weirdstreamer.music.MusicBrowser?>(null)
        private set

    private fun openMusic() {
        val repo = serverRepository ?: return
        val libraryId = currentLibraryId ?: return
        if (music?.lib == libraryId && music?.repo === repo) return
        music?.close()
        music = com.vargon.weirdstreamer.music.MusicBrowser(repo, libraryId, repo.signedInAs()?.second == true, getApplication())
        pendingMusic?.let { then -> pendingMusic = null; then(music!!) }
    }

    // A page to open once a music library's views are open (now playing's Go to album and artist)
    private var pendingMusic: ((com.vargon.weirdstreamer.music.MusicBrowser) -> Unit)? = null

    /** Opens music library [lib]'s views (in Library view) and then [then] on them. */
    fun goToMusic(lib: String, then: (com.vargon.weirdstreamer.music.MusicBrowser) -> Unit) {
        music?.takeIf { it.lib == lib && isLibraryView }?.let { m ->
            m.pages.clear()
            then(m)
            return
        }
        val source = currentSource ?: return
        val key = "${source.serverAddress}|$lib"
        libraryModeMap = libraryModeMap + (key to true)
        credentialManager.setLibraryMode(key, true)
        openTitle = null
        openCollection = null
        openUserCollection = null
        pendingMusic = then
        currentPathDisplayName = null
        loadPath(source, lib)
    }

    private fun closeMusic() {
        music?.close()
        music = null
    }

    /** Plays a folder's audio file, its folder's audio files as the queue. */
    fun playAudioFile(item: FileItem) {
        val repo = serverRepository ?: return
        val files = fileList.filter { !it.isDirectory && it.type == "audio" }
        val tracks = files.map { f ->
            val path = f.originalPath ?: f.path // a server's file: path is its stream's address, originalPath its client path
            // its tags as the scan read them (any library's), else its name and folder
            val tags = f.music
            com.vargon.weirdstreamer.api.models.MusicTrack(
                path = path,
                title = tags?.title?.takeIf { it.isNotBlank() }
                    ?: f.name.substringBeforeLast('.').takeIf { path.substringAfterLast('/').toIntOrNull() == null } ?: f.name,
                artist = tags?.artist.orEmpty(),
                duration = f.duration ?: 0.0,
                format = f.format.orEmpty(),
                // a CD image's track (<sheet>/<n>) is raw audio the server sends as FLAC
                codec = if (Regex("\\.(toc|cue)/\\d+$", RegexOption.IGNORE_CASE).containsMatchIn(path)) "cdda" else tags?.codec.orEmpty(),
                album = tags?.album?.takeIf { it.isNotBlank() } ?: currentPathDisplayName ?: "",
                cover = f.thumbnailUrl, // its embedded picture, else its folder's cover.jpg
                trackGain = tags?.trackGain,
                albumGain = tags?.albumGain
            )
        }
        val start = files.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
        com.vargon.weirdstreamer.music.MusicPlayer.play(getApplication(), repo, currentLibraryId, tracks, start)
    }

    fun loadLibrary() {
        if (libraryType == "music") {
            openMusic()
            loadContinueWatching()
            return
        }
        val repo = serverRepository ?: return
        val libraryId = currentLibraryId ?: return
        viewModelScope.launch {
            libraryLoading = true
            libraryError = null
            val result = repo.library(libraryId)
            libraryListing = result.getOrNull()
            libraryError = result.exceptionOrNull()?.let { it.localizedMessage ?: "Failed to load library" }
            libraryLoading = false
        }
        loadContinueWatching()
    }

    fun openLibraryTitle(kind: String, tmdbId: Int) {
        screenScroll.remove("title:$kind:$tmdbId")
        lastPlayedFile = null // it opens where the title picks up
        toolbarKeepsFocus = false
        val repo = serverRepository ?: return
        val libraryId = currentLibraryId ?: return
        viewModelScope.launch {
            titleLoading = true
            val result = repo.libraryTitle(libraryId, kind, tmdbId)
            openTitle = result.getOrNull()
            if (result.isFailure) libraryError = result.exceptionOrNull()?.localizedMessage
            titleLoading = false
        }
    }

    fun closeLibraryTitle() {
        openTitle = null
    }

    /** Leaves Library view for the server's list of libraries. */
    fun leaveLibrary() {
        val source = currentSource ?: return
        val repo = currentRepository ?: return
        openTitle = null
        openCollection = null
        openUserCollection = null
        closeMusic()
        currentPathDisplayName = null
        loadPath(source, repo.getInitialPath())
    }

    // ---- Fixing TMDB matches (admins; MatchModel.kt) ----

    /** The file or folder whose Fix dialog is open, if any. */
    var matchTarget by mutableStateOf<com.vargon.weirdstreamer.ui.components.MatchTarget?>(null)
        private set

    /** Fix is offered: an admin's account, in a library with a type (movies or TV). */
    val canFixMatches: Boolean
        get() = libraryType != null && serverRepository?.signedInAs()?.second == true

    /** Opens Fix for a file (its client path) or a folder standing for one title. */
    fun openMatch(path: String, isDir: Boolean, name: String, wholeTitle: Boolean = false) {
        matchTarget = com.vargon.weirdstreamer.ui.components.MatchTarget(path, isDir, name, wholeTitle)
    }

    /** Closes Fix; after a change, what's on screen is loaded again (a title page that's gone closes). */
    fun closeMatch(changed: Boolean) {
        matchTarget = null
        if (!changed) return
        val repo = serverRepository ?: return
        viewModelScope.launch {
            val libraryId = currentLibraryId
            openTitle?.let { t ->
                val fresh = libraryId?.let { repo.libraryTitle(it, t.kind, t.tmdbId).getOrNull() }
                if (openTitle?.tmdbId == t.tmdbId) openTitle = fresh // null: matched to another title
            }
            if (isLibraryView && libraryId != null) {
                repo.library(libraryId).getOrNull()?.let { if (libraryListing?.libraryId == it.libraryId) libraryListing = it }
            } else if (openTitle == null) {
                val path = currentPath
                repo.browse(path).getOrNull()?.let { fresh ->
                    if (currentPath != path) return@let
                    fileList = fresh
                    updateSortedList()
                }
            }
        }
    }

    /** Server-relative artwork and thumbnail URLs as absolute URLs. */
    fun serverUrl(url: String?): String? = serverRepository?.absoluteUrl(url)

    /** Plays a Library-view file; [queue] (the title's files) becomes the player's previous/next list. */
    /**
     * Reports the player's position in a server file (by its player path) to the server, for its
     * Streams page and the user's progress. A download played from the phone records it here and
     * sends it to its server when it can. [discTitle]: the disc title playing (0: main title).
     */
    fun reportPlayback(path: String, positionMs: Long, paused: Boolean, ended: Boolean = false, discTitle: Int = 0) {
        if (path.startsWith("file://")) {
            val download = DownloadStore.items.value.firstOrNull { it.localFile == path.removePrefix("file://") } ?: return
            LocalProgress.record(download.serverAddress, download.sourcePath, positionMs / 1000.0, ended)
            val repo = serverRepository?.takeIf { it.address == download.serverAddress } ?: return
            viewModelScope.launch { syncLocalProgress(repo) }
            downloadAhead(repo, download.sourcePath, positionMs, ended)
            return
        }
        val repo = serverRepository ?: return
        val originalPath = getFileItemForPath(path)?.originalPath ?: return
        viewModelScope.launch { repo.reportPlayback(originalPath, positionMs / 1000.0, paused, ended, discTitle) }
        downloadAhead(repo, originalPath, positionMs, ended)
    }

    // The episodes Download ahead ran for (server and path), once each while the app runs
    private val aheadDone = mutableSetOf<String>()

    /** Download ahead (phone): a couple of minutes into an episode (or at the end of a shorter one), its next ones download. */
    private fun downloadAhead(repo: ServerRepository, originalPath: String, positionMs: Long, ended: Boolean) {
        if (!DownloadStore.downloadAhead || (positionMs < DownloadAhead.AFTER_MS && !ended)) return
        val key = repo.address + "\n" + originalPath
        if (!aheadDone.add(key)) return
        viewModelScope.launch {
            runCatching { DownloadAhead.run(getApplication(), repo, originalPath) { repo.absoluteUrl(it) } }
                .onFailure { aheadDone.remove(key) } // offline, say: next report tries again
        }
    }

    // ---- Playback progress: resume points, watched marks and Continue Watching ----

    /** Where the player should start the video it's about to open, in ms; it reads this once. */
    var playbackStartMs = 0L
        private set

    /** Videos in progress on the current server, for the Continue Watching row. */
    var continueItems by mutableStateOf<List<ContinueItem>>(emptyList())
        private set

    /** The Recently Added rows, by heading: this library's, or one per library on the home screen. */
    var newRows by mutableStateOf<List<Pair<String, List<ContinueItem>>>>(emptyList())
        private set

    /** TV: the card last focused in each row above a grid (by heading), kept while the grid
     *  scrolls the rows out of composition: coming back, focus returns to it. */
    val rowFocus = androidx.compose.runtime.mutableStateMapOf<String, String>()

    /** [rowFocus]'s key for a row of the page shown. */
    fun rowKey(heading: String) = "$rowsPage|$heading"

    init {
        // A song played leaves the playlist: the row follows
        com.vargon.weirdstreamer.music.MusicPlayer.onPlayed = { path ->
            if (path in playlistPaths) serverRepository?.let { repo -> viewModelScope.launch { loadPlaylist(repo) } }
        }
    }

    // ---- My Playlist (ui/components/MyPlaylist.kt): the account's own list, a row below Continue Watching ----

    /** Its first entries, for the home screen's row. */
    var playlistItems by mutableStateOf<List<ContinueItem>>(emptyList())
        private set
    /** Every entry's client path, in order. */
    var playlistPaths by mutableStateOf<Set<String>>(emptySet())
        private set
    /** The whole playlist, while its editor is open. */
    var playlistEditing by mutableStateOf<List<ContinueItem>?>(null)
        private set
    /** The menu open over the browser (a tile's). */
    var actionMenu by mutableStateOf<com.vargon.weirdstreamer.ui.components.ActionMenu?>(null)

    fun openActions(title: String, actions: List<com.vargon.weirdstreamer.ui.components.MenuAction>) {
        if (actions.isNotEmpty()) actionMenu = com.vargon.weirdstreamer.ui.components.ActionMenu(title, actions)
    }

    fun playlistFiles(paths: List<String>) = com.vargon.weirdstreamer.api.models.PlaylistTarget(
        paths = serverRepository?.let { repo -> paths.map { repo.encoded(it) } })

    // The changes, one after another, each followed by the row's entries
    private val playlistTurn = kotlinx.coroutines.sync.Mutex()

    private fun changePlaylist(failed: String = "My Playlist couldn't be changed", then: (com.vargon.weirdstreamer.api.models.MyPlaylistReply) -> Unit = {},
                               request: suspend (com.vargon.weirdstreamer.api.ApiService) -> retrofit2.Response<com.vargon.weirdstreamer.api.models.MyPlaylistReply>) {
        val repo = serverRepository ?: return
        viewModelScope.launch {
            playlistTurn.lock()
            try {
                val (got, err) = com.vargon.weirdstreamer.ui.components.attempt { request(repo.api) }
                if (got == null) toast("$failed: $err") else then(got)
                loadPlaylist(repo)
            } finally {
                playlistTurn.unlock()
            }
        }
    }

    private fun toast(text: String) =
        android.widget.Toast.makeText(getApplication(), text, android.widget.Toast.LENGTH_SHORT).show()

    fun addToPlaylist(target: com.vargon.weirdstreamer.api.models.PlaylistTarget) = changePlaylist(then = { r ->
        toast(when (r.added) {
            0 -> "Already on My Playlist"
            1 -> "Added to My Playlist"
            else -> "Added ${r.added} ${if (r.unwatched) "unwatched " else ""}to My Playlist"
        })
    }) { it.addToMyPlaylist(target) }

    fun removeFromPlaylist(paths: List<String>) {
        playlistItems = playlistItems.filter { it.path !in paths }
        playlistEditing = playlistEditing?.filter { it.path !in paths }
        changePlaylist { it.removeFromMyPlaylist(playlistFiles(paths)) }
    }

    fun clearPlaylist() {
        playlistItems = emptyList()
        playlistEditing = playlistEditing?.let { emptyList() }
        changePlaylist { it.removeFromMyPlaylist(com.vargon.weirdstreamer.api.models.PlaylistTarget(all = true)) }
    }

    /** The editor's: the entries in a new order, shown at once and then saved. */
    fun orderPlaylist(items: List<ContinueItem>, save: Boolean = true) {
        playlistEditing = items
        if (save) changePlaylist { it.orderMyPlaylist(playlistFiles(items.map { i -> i.path })) }
    }

    fun editPlaylist() {
        val repo = serverRepository ?: return
        viewModelScope.launch {
            val (got, err) = com.vargon.weirdstreamer.ui.components.attempt { repo.api.myPlaylist() }
            if (got == null) toast("My Playlist couldn't be loaded: $err")
            else playlistEditing = got.items.orEmpty()
        }
    }

    fun closePlaylistEditor() { playlistEditing = null }

    private suspend fun loadPlaylist(repo: ServerRepository) {
        val got = runCatching { repo.api.myPlaylist(PLAYLIST_ROW).body() }.getOrNull() ?: return
        if (serverRepository?.address != repo.address) return
        playlistItems = got.items.orEmpty()
        playlistPaths = got.paths.orEmpty().toSet()
    }

    /** A server file's client path, by the path it's opened with; null for one of a share. */
    fun serverPathOf(path: String): String? = if (serverRepository == null) null else getFileItemForPath(path)?.originalPath

    /** The account's slideshows (ui/components/Slideshows.kt). */
    val slideshows = com.vargon.weirdstreamer.ui.components.SlideshowsModel(viewModelScope, { serverRepository }, ::toast)

    // The entry being played from the playlist (its client path), and the one after it: asked for as it starts,
    // since a finished entry leaves the list.
    private var playlistPlaying: String? = null
    private var playlistNext: ContinueItem? = null

    /** Plays an entry, going on through the playlist: a video in the player, songs as a queue up to the next video. */
    fun playPlaylistItem(item: ContinueItem, ask: Boolean = true, fromDownload: Boolean = true, fromStart: Boolean = false) {
        val repo = serverRepository ?: return
        if (item.track == null) {
            playContinue(item, ask, fromDownload, fromStart)
            playlistPlaying = item.path
            return
        }
        viewModelScope.launch {
            val (run, err) = com.vargon.weirdstreamer.ui.components.attempt { repo.api.myPlaylistRun(repo.encoded(item.path)) }
            val songs = (run?.items ?: listOf(item)).mapNotNull { it.track }
            if (run == null) toast("The rest of My Playlist couldn't be loaded: $err")
            com.vargon.weirdstreamer.music.MusicPlayer.play(getApplication(), repo, item.libraryId, songs, 0)
            com.vargon.weirdstreamer.music.MusicPlayer.then = run?.next?.let { next -> { playPlaylistItem(next, ask = false) } }
        }
    }

    /** Goes on to what's after [original] on the playlist; [close] ends the player (a song next, or nothing). */
    private fun playlistGoesOn(original: String, fromDownload: Boolean, close: () -> Unit) {
        val playing = selectedVideoPath
        viewModelScope.launch {
            val next = playlistNext ?: serverRepository?.segments(original, playlist = true)?.next
            if (selectedVideoPath != playing) return@launch // left the player meanwhile
            if (next == null || next.track != null) close()
            if (next != null) playPlaylistItem(next, ask = false, fromDownload = fromDownload)
        }
    }

    /** The playlist entry playing in the player at [path], if it was started from the playlist. */
    private fun playlistEntryAt(path: String): String? {
        val server = if (path.startsWith("file://")) localPlaybackOf ?: return null else path
        return playlistPlaying?.takeIf { it == getFileItemForPath(server)?.originalPath }
    }

    /** Phone: the Settings tab shown, by name; kept while a video plays over Settings. */
    var settingsTab by mutableStateOf("App")

    /** Whether the page leads with rows: Continue Watching, My Playlist, Recently Added, the Guide's. */
    // (the home screen's Guide is a tile among its libraries, HomeTiles; a library's own page has a Guide row)
    val hasTopRows: Boolean get() = continueItems.isNotEmpty() || (atFrontPage && playlistItems.isNotEmpty()) || newRows.isNotEmpty() || !guideRow.isNullOrEmpty()

    // ---- The Guide (docs/GUIDE.md): live channels the server plans ----

    /** The Guide row's: the library whose Guide it opens ("" the home screen's), null for no row. */
    var guideRow by mutableStateOf<String?>(null)
        private set

    /** The Guide open: "" the home screen's, a library's ID its own; null when it's closed. */
    var guideOpen by mutableStateOf<String?>(null)
        private set

    /** The server the Guide is on (the server open). */
    val guideServer: ServerRepository? get() = serverRepository

    fun openGuide(library: String) {
        com.vargon.weirdstreamer.music.MusicPlayer.pause()
        guideOpen = library
    }

    fun closeGuide() { guideOpen = null }

    /** Phone: the video a folder opened for shows first (the Guide's Jump to Original), once. */
    private var scrollTo: Pair<String, String>? = null

    fun takeScrollTo(folder: String): String? = scrollTo?.takeIf { it.first == folder }?.second?.also { scrollTo = null }

    /**
     * The Guide's "Jump to Original": leaves the Guide and plays the file [clientPath] in the normal player from
     * [atMs], opened where its library shows it, so the player's Back lands there with it selected. A library in
     * Library view opens on its posters (a movie library showing collections goes back to posters) with the
     * program's title ([program]: its kind and TMDB ID) or the unmatched file selected; else its folder.
     */
    fun jumpToOriginal(clientPath: String, atMs: Long, program: com.vargon.weirdstreamer.api.models.ProgramInfo?) {
        val source = currentSource ?: return
        val repo = serverRepository ?: return
        val folder = clientPath.substringBeforeLast("/", "")
        if (folder.isEmpty()) return
        guideOpen = null
        openTitle = null; openCollection = null; openUserCollection = null
        val libraryId = repo.libraryIdOf(folder)
        enterLibrary(libraryId)
        val key = "${source.serverAddress}|$libraryId"
        if (showsPosters(repo, libraryId, key)) jumpIntoLibrary(source, repo, libraryId, key, clientPath, atMs, program)
        else jumpIntoFolder(source, repo, folder, clientPath, atMs)
    }

    /** Whether the library [libraryId] ([key]: the server and it) is shown in Library view (posters), not as folders. */
    private fun showsPosters(repo: ServerRepository, libraryId: String, key: String): Boolean =
        repo.libraryTypeFor(libraryId) != null &&
            (libraryModeMap[key] ?: libraryModeCache.getOrPut(key) { credentialManager.isLibraryMode(key) })

    /** Whether the library [libraryId] of the server open shows title pages (Library view). */
    fun opensTitlePages(libraryId: String): Boolean {
        val source = currentSource ?: return false
        return libraryId.isNotEmpty() && showsPosters(serverRepository ?: return false, libraryId, "${source.serverAddress}|$libraryId")
    }

    /** Opens a title's page in its library, from a player that has just closed (a person's window there). */
    fun jumpToTitle(libraryId: String, kind: String, tmdbId: Int) = jumpToContinue(ContinueItem(
        path = "$libraryId/", name = "", libraryId = libraryId,
        metadata = com.vargon.weirdstreamer.api.models.ContinueMetadata(kind = if (kind == "show") "episode" else kind, tmdbId = tmdbId)))

    /** The episode a title page opened by Jump to Episode starts on (its client path), taken once. */
    private var titleFocus: String? = null

    fun takeTitleFocus(): String? = titleFocus.also { titleFocus = null }

    /**
     * A Continue Watching or Recently Added card's "Jump to Episode" (or Movie, or Video): shows it where its library
     * does, without playing. A library in Library view opens the title's page, an episode on its season with it
     * selected (Back goes to the posters with the title selected); an unmatched file is selected among the posters.
     * A library shown as folders opens the file's folder with it selected.
     */
    fun jumpToContinue(item: ContinueItem) {
        val source = currentSource ?: return
        val repo = serverRepository ?: return
        continueChoice = null
        resumeChoice = null
        playbackQueue = emptyList()
        val clientPath = item.path
        val folder = clientPath.substringBeforeLast("/", "")
        if (folder.isEmpty()) return
        openTitle = null; openCollection = null; openUserCollection = null
        val libraryId = item.libraryId
        val key = "${source.serverAddress}|$libraryId"
        val album = item.track?.albumId.orEmpty()
        if (album.isNotEmpty() && showsPosters(repo, libraryId, key)) {
            goToMusic(libraryId) { it.openAlbum(album) }
            return
        }
        enterLibrary(libraryId)
        if (!showsPosters(repo, libraryId, key)) {
            if (currentPath != folder) {
                currentPathDisplayName = getDisplayName(folder)
                loadPath(source, folder)
            }
            val stream = repo.getStreamUrl(clientPath)
            recordSelection(folder, stream)
            folderScroll.remove(folder)
            scrollTo = folder to stream
            return
        }
        // Collections (made or TMDB's) can't show the title selected: back to posters
        if ((subViewMap[key] ?: credentialManager.librarySubView(key)) != "posters") {
            subViewMap = subViewMap + (key to "posters")
            credentialManager.setLibrarySubView(key, "posters")
        }
        val title = item.jumpTitle
        val tileKey = if (title != null) "${title.first}:${title.second}" else "file:$clientPath"
        libraryReturn = LibraryReturn(libraryId, tileKey, 0, 0)
        if (currentPath != libraryId) {
            currentPathDisplayName = null
            loadPath(source, libraryId)
        }
        viewModelScope.launch {
            withTimeoutOrNull(15_000) {
                while (currentPath != libraryId || isLoading || libraryListing?.libraryId != libraryId) delay(100)
            }
            if (currentPath != libraryId || selectedVideoPath != null) return@launch
            // Where the tile is in the grid (after a Continue Watching row, and the Unmatched heading)
            libraryListing?.takeIf { it.libraryId == libraryId }?.let { l ->
                val top = if (hasTopRows) 1 else 0
                val t = l.titles.indexOfFirst { "${it.kind}:${it.tmdbId}" == tileKey }
                val u = l.unmatched.indexOfFirst { "file:${it.path}" == tileKey }
                val index = when {
                    t >= 0 -> top + t
                    u >= 0 -> top + l.titles.size + 1 + u
                    else -> 0
                }
                libraryReturn = LibraryReturn(libraryId, tileKey, index, 0)
            }
            if (title != null) {
                titleFocus = clientPath.takeIf { !it.endsWith("/") } // (jumpToTitle's names no file)
                openLibraryTitle(title.first, title.second)
            }
        }
    }

    private fun jumpIntoFolder(source: MediaSource, repo: ServerRepository, folder: String, clientPath: String, atMs: Long) {
        if (currentPath != folder) {
            currentPathDisplayName = getDisplayName(folder)
            loadPath(source, folder)
        }
        val stream = repo.getStreamUrl(clientPath)
        recordSelection(folder, stream)
        folderScroll.remove(folder)
        scrollTo = folder to stream
        viewModelScope.launch {
            // the folder's listing first, so the player knows the file (and goes on to the next in the folder)
            withTimeoutOrNull(15_000) {
                while (currentPath != folder || isLoading || fileList.none { it.originalPath == clientPath }) delay(100)
            }
            if (currentPath != folder || guideOpen != null || selectedVideoPath != null) return@launch
            val item = fileList.firstOrNull { it.originalPath == clientPath }
            if (item == null) playbackQueue = listOf(FileItem(name = clientPath.substringAfterLast('/'), path = stream,
                isDirectory = false, type = "video", originalPath = clientPath))
            startJump(item?.path ?: stream, atMs, inFolder = item != null)
        }
    }

    private fun jumpIntoLibrary(source: MediaSource, repo: ServerRepository, libraryId: String, key: String, clientPath: String,
                                atMs: Long, program: com.vargon.weirdstreamer.api.models.ProgramInfo?) {
        // Collections (made or TMDB's) can't show the title selected: back to posters, as the user would see them next
        if ((subViewMap[key] ?: credentialManager.librarySubView(key)) != "posters") {
            subViewMap = subViewMap + (key to "posters")
            credentialManager.setLibrarySubView(key, "posters")
        }
        val title = program?.takeIf { it.tmdbId > 0 && (it.kind == "movie" || it.kind == "show") }
        val tileKey = if (title != null) "${title.kind}:${title.tmdbId}" else "file:$clientPath"
        libraryReturn = LibraryReturn(libraryId, tileKey, 0, 0)
        if (currentPath != libraryId) {
            currentPathDisplayName = null
            loadPath(source, libraryId)
        }
        viewModelScope.launch {
            // The title's files, for the player's queue (a season's episodes go on to the next)
            val detail = title?.let { repo.libraryTitle(libraryId, it.kind, it.tmdbId).getOrNull() }
            val files = detail?.let { d ->
                d.seasons.orEmpty().map { s -> s.episodes.flatMap { it.files } }.firstOrNull { q -> q.any { it.path == clientPath } }
                    ?: d.files.orEmpty().takeIf { q -> q.any { it.path == clientPath } }
                    ?: d.otherFiles.orEmpty().takeIf { q -> q.any { it.path == clientPath } }
            }
            withTimeoutOrNull(15_000) {
                while (currentPath != libraryId || isLoading || libraryListing?.libraryId != libraryId) delay(100)
            }
            if (guideOpen != null || selectedVideoPath != null) return@launch
            // Where the tile is in the grid (after a Continue Watching row, and the Unmatched heading)
            libraryListing?.takeIf { it.libraryId == libraryId }?.let { l ->
                val top = if (hasTopRows) 1 else 0
                val t = l.titles.indexOfFirst { "${it.kind}:${it.tmdbId}" == tileKey }
                val u = l.unmatched.indexOfFirst { "file:${it.path}" == tileKey }
                val index = when {
                    t >= 0 -> top + t
                    u >= 0 -> top + l.titles.size + 1 + u
                    else -> 0
                }
                libraryReturn = LibraryReturn(libraryId, tileKey, index, 0)
            }
            val file = files?.firstOrNull { it.path == clientPath }
            playbackQueue = if (file != null) files.map { repo.fileItemFor(it) }
                else listOf(FileItem(name = clientPath.substringAfterLast('/'), path = repo.getStreamUrl(clientPath),
                    isDirectory = false, type = "video", originalPath = clientPath))
            startJump(playbackQueue.first { it.originalPath == clientPath }.path, atMs, inFolder = false)
        }
    }

    private fun startJump(path: String, atMs: Long, inFolder: Boolean) {
        startedInFolder = inFolder
        localPlaybackOf = null
        playbackStartMs = atMs
        selectedVideoPath = path
    }

    /** False until the page's rows have loaded, for the first time: it's shown once they're there, not before. */
    var continueReady by mutableStateOf(true)
        private set

    /** The user's progress in a video by its player path (server results, or offline play). */
    fun playbackFor(path: String): Playback? {
        val item = getFileItemForPath(path) ?: return null
        return newestProgress(item)
    }

    private fun newestProgress(item: FileItem): Playback? {
        val server = item.playback
        val local = serverRepository?.let { repo -> item.originalPath?.let { LocalProgress.get(repo.address, it) } }
        if (local == null || (server != null && server.updatedAt >= local.updatedAt)) return server
        return Playback(
            position = if (local.ended) 0.0 else local.position,
            duration = server?.duration ?: item.duration ?: 0.0,
            watched = local.ended || server?.watched == true,
            updatedAt = local.updatedAt
        )
    }

    /** Where to resume a video, in seconds (0: from the start). */
    fun resumeSeconds(path: String): Double = playbackFor(path)?.resumeAt ?: 0.0

    /** Sends progress in downloads played offline to the server it came from. */
    private suspend fun syncLocalProgress(repo: ServerRepository) {
        val pending = LocalProgress.unsynced(repo.address)
        if (pending.isEmpty()) return
        val items = pending.map {
            SyncedPlayback(Base64.encodeToString(it.sourcePath.toByteArray(), Base64.NO_WRAP), it.position, it.ended, it.updatedAt)
        }
        if (repo.syncPlayback(items).isSuccess) LocalProgress.markSynced(pending)
    }

    private class TopRows(val continuing: List<ContinueItem>, val new: List<Pair<String, List<ContinueItem>>>, val guide: String?)

    // Each page's rows as they last were (by rowsPage): back on it they show at once, and then are asked for again.
    private val rowsOf = HashMap<String, TopRows>()

    /** The page the rows are for: a server and one of its libraries, or its front page. */
    var rowsPage = ""
        private set
    private var rowsAsked = 0

    /** TV: the row whose card was last focused on each page, if focus was on the rows and not below them. */
    val lastRow = androidx.compose.runtime.mutableStateMapOf<String, String>()

    fun loadContinueWatching() {
        // A library's own page (Library view, or its top folder) shows its own library's; the
        // server's front page shows every library's. Other folders and SMB shares have none.
        val repo = serverRepository
        val atLibraryRoot = repo?.getParentPath(currentPath) == ""
        val libraryId = when {
            isLibraryView -> currentLibraryId
            atLibraryRoot -> repo?.libraryIdOf(currentPath)
            else -> null
        }
        val none = repo == null || (!isLibraryView && !atLibraryRoot && repo.getParentPath(currentPath) != null)
        val page = if (none) "" else "${repo!!.address}|${credentialManager.getServerAccount(repo.address).orEmpty()}|${libraryId.orEmpty()}"
        val asked = ++rowsAsked
        val known = rowsOf[page]
        if (page != rowsPage) {
            rowsPage = page
            showRows(known ?: TopRows(emptyList(), emptyList(), null))
        }
        // Whenever the server answers, progress played offline goes to it.
        if (repo != null) viewModelScope.launch { syncLocalProgress(repo) }
        continueReady = none || known != null
        if (none) return
        repo!!
        viewModelScope.launch {
            try {
                // Together, and shown together. Offline, each keeps what it had.
                val rows = kotlinx.coroutines.coroutineScope {
                    val continuing = async { repo.continueWatching(libraryId).getOrNull() }
                    val new = async {
                        if (libraryId != null) repo.newAdditions(libraryId).getOrNull()?.let { new ->
                            if (new.isEmpty()) emptyList() else listOf("Recently Added" to new)
                        } else repo.newAdditionsByLibrary().getOrNull()
                            ?.filter { it.items.isNotEmpty() }?.map { "Recently Added in ${it.libraryName}" to it.items }
                    }
                    // The Guide row: the home screen's Guide, or the library's own
                    val guide = async { if (repo.guideAvailable(libraryId)) libraryId.orEmpty() else null }
                    val playlist = async { loadPlaylist(repo) }
                    val shows = async { slideshows.load(repo) }
                    playlist.await(); shows.await()
                    TopRows(continuing.await() ?: known?.continuing.orEmpty(), new.await() ?: known?.new.orEmpty(), guide.await())
                }
                if (asked != rowsAsked) return@launch // another page's (or a newer request) since
                rowsOf[page] = rows
                showRows(rows)
            } finally {
                if (asked == rowsAsked) continueReady = true
            }
        }
    }

    private fun showRows(rows: TopRows) {
        continueItems = rows.continuing
        newRows = rows.new
        guideRow = rows.guide
    }

    /** Plays a Continue Watching entry (or the show's next episode) from where it stopped, or [fromStart]. */
    fun playContinue(item: ContinueItem, ask: Boolean = true, fromDownload: Boolean = true, fromStart: Boolean = false) {
        val repo = serverRepository ?: return
        val file = repo.fileItemFor(item)
        playbackQueue = listOf(file)
        playVideo(file.path, fromStart = fromStart, ask = ask, fromDownload = fromDownload)
    }

    /** Plays a library video from the start by its client path (Settings' Damaged videos). */
    fun playServerFile(path: String, name: String, duration: Double) {
        val repo = serverRepository ?: return
        val file = FileItem(name = name, path = repo.getStreamUrl(path), isDirectory = false, type = "video",
            duration = duration.takeIf { it > 0 }, originalPath = path)
        playbackQueue = listOf(file)
        playVideo(file.path, fromStart = true, ask = false, fromDownload = false)
    }

    fun removeFromContinue(item: ContinueItem) {
        val repo = serverRepository ?: return
        continueItems = continueItems - item
        viewModelScope.launch { repo.removeFromContinue(item.path) }
    }

    /** Takes a video off this account's Recently Added rows; then they're asked again, so the next arrival fills in. */
    fun removeFromNewAdditions(item: ContinueItem) {
        val repo = serverRepository ?: return
        newRows = newRows.map { (heading, items) -> heading to items.filter { it.path != item.path } }.filter { it.second.isNotEmpty() }
        viewModelScope.launch {
            if (repo.removeFromNewAdditions(item.path).isSuccess) loadContinueWatching()
        }
    }

    /** Marks videos (server paths) watched or unwatched, then shows it. */
    /**
     * A playing video's intro and credits (by its player path), or null (SMB, offline). A
     * download's are the ones saved with it (DownloadWorker keeps them up to date).
     */
    suspend fun segmentsFor(path: String): com.vargon.weirdstreamer.api.models.MediaSegments? {
        if (path.startsWith("file://")) {
            // Played from My Playlist, what's next is the playlist's
            playlistEntryAt(path)?.let { playlistNext = serverRepository?.segments(it, playlist = true)?.next }
            return DownloadStore.ofLocalPath(path)?.let { DownloadStore.savedSegments(it) }
        }
        val repo = serverRepository ?: return null
        val original = getFileItemForPath(path)?.originalPath ?: return null
        val listed = playlistEntryAt(path) != null
        return repo.segments(original, playlist = listed).also { if (listed && playlistPlaying == original) playlistNext = it?.next }
    }

    /** Who's on screen when in the video playing from the server at [path] (SceneCast.kt); null for a download. */
    suspend fun scenesFor(path: String): com.vargon.weirdstreamer.api.models.VideoScenes? {
        if (path.startsWith("file://") || path.startsWith("smb://")) return null
        return serverRepository?.scenes(getFileItemForPath(path)?.originalPath ?: return null)
    }

    /**
     * Skip Credits: this video counts as finished, then the next plays (the queue's, else the
     * show's next episode). False when there's none, for the player to close. One played from the
     * Downloads list goes on to the show's next downloaded episode (it may be offline).
     */
    fun playAfterCredits(path: String, positionMs: Long, next: ContinueItem?): Boolean {
        reportPlayback(path, positionMs, paused = true, ended = true)
        playlistEntryAt(path)?.let { entry ->
            val after = playlistNext ?: return false
            if (after.track != null) { playPlaylistItem(after); return false } // the player closes for the songs
            playlistGoesOn(entry, path.startsWith("file://")) {}
            return true
        }
        if (path.startsWith("file://") && localPlaybackOf == null) {
            val after = DownloadStore.ofLocalPath(path)?.let { DownloadStore.nextEpisode(it) } ?: return false
            playDownload(after)
            return true
        }
        val current = if (path.startsWith("file://")) localPlaybackOf ?: path else path
        val videos = getVideosInCurrentFolder()
        val i = videos.indexOf(current)
        if (i != -1 && i < videos.size - 1) {
            playVideo(videos[i + 1], ask = false, fromDownload = path.startsWith("file://"))
            return true
        }
        if (next != null) {
            playContinue(next, ask = false, fromDownload = path.startsWith("file://"))
            return true
        }
        return false
    }

    /** Has the players skip a show's intros and credits by themselves, then shows the change. */
    fun setAutoSkip(tmdbId: Int, on: Boolean) {
        val repo = serverRepository ?: return
        viewModelScope.launch {
            if (repo.setAutoSkip(tmdbId, on).isSuccess) {
                openTitle = openTitle?.takeIf { it.tmdbId == tmdbId }?.copy(autoSkip = on) ?: openTitle
            }
        }
    }

    fun setWatched(originalPaths: List<String>, watched: Boolean) {
        val repo = serverRepository ?: return
        viewModelScope.launch {
            if (repo.setWatched(originalPaths, watched).isSuccess) {
                originalPaths.forEach { LocalProgress.forget(repo.address, it) }
                refreshProgress()
            }
        }
    }

    /**
     * The app came back from the background (`MainActivity.onStart` after `onStop`): what it shows may be
     * stale (watched elsewhere, the server restarted, the network changed). Its pooled connections are
     * dropped, and the screen is loaded again: quietly ([refreshProgress]), or in full when it showed an
     * error. Not while a video, photo or the Guide is open: those keep themselves current.
     */
    fun returnedFromBackground() {
        lockIfPinned()
        viewModelScope.launch {
            // Off the main thread: closing a TLS connection writes to it (its close_notify), which Android
            // refuses there (NetworkOnMainThreadException).
            withContext(Dispatchers.IO) {
                com.vargon.weirdstreamer.api.ApiClient.dropConnections(*listOfNotNull(runCatching { WeirdStreamerApplication.getOkHttpClient() }.getOrNull()).toTypedArray())
            }
            refreshAfterBackground()
        }
    }

    private fun refreshAfterBackground() {
        if (selectedVideoPath != null || selectedImagePath != null || selectedPdfPath != null || guideOpen != null || slideshows.playing != null) return
        val source = currentSource ?: return
        Log.i("MediaViewModel", "Back from the background: ${if (errorMessage != null || authRequiredSource != null) "loading again" else "refreshing"}")
        // The thumbnail events' stream gives up after a few failed retries (a server down a while).
        (currentRepository as? ServerRepository)?.getToken()?.let { startThumbnailUpdates(source.serverAddress, it) }
        when {
            isLoading -> return
            errorMessage != null || authRequiredSource != null -> loadPath(source, currentPath)
            else -> refreshProgress()
        }
    }

    /**
     * Reloads what's on screen for its new progress, quietly (no spinner, scroll kept): the title
     * page, the library, or the folder, and Continue Watching.
     */
    fun refreshProgress() {
        val repo = serverRepository ?: return
        viewModelScope.launch {
            syncLocalProgress(repo)
            val libraryId = currentLibraryId
            openTitle?.let { t ->
                if (libraryId != null) repo.libraryTitle(libraryId, t.kind, t.tmdbId).getOrNull()?.let { fresh ->
                    if (openTitle?.tmdbId == fresh.tmdbId) openTitle = fresh
                }
            }
            openUserCollection?.let { c ->
                if (libraryId != null) runCatching { repo.api.getUserCollection(libraryId, c.id).body() }.getOrNull()?.let { fresh ->
                    if (openUserCollection?.id == fresh.id) openUserCollection = fresh
                }
            }
            openCollection?.let { c ->
                if (libraryId != null) repo.libraryCollection(libraryId, c.id).getOrNull()?.let { fresh ->
                    if (openCollection?.id == fresh.id) openCollection = fresh
                }
            }
            if (isLibraryView && libraryId != null) {
                repo.library(libraryId).getOrNull()?.let { if (libraryListing?.libraryId == it.libraryId) libraryListing = it }
            } else {
                val path = currentPath
                repo.browse(path).getOrNull()?.let { fresh ->
                    if (currentPath != path) return@let
                    val byPath = fresh.associateBy { it.path }
                    fileList = fileList.map { old -> byPath[old.path]?.let { old.copy(playback = it.playback) } ?: old }
                    updateSortedList()
                }
            }
            playbackQueue = playbackQueue.map { q -> fileList.firstOrNull { it.path == q.path } ?: q }
            loadContinueWatching()
        }
    }

    /** Plays a title's file from [atMs] (one of a person's scenes). */
    // Title pages' groups of extras opened or closed by hand, by title and group
    private val extrasToggled = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

    /** Whether a group of a title's extras shows its files: those in none always, else open unless there are many in all. */
    fun extrasOpen(title: TitleDetail, group: String): Boolean =
        group.isEmpty() || extrasToggled["${title.kind}:${title.tmdbId}/$group"] ?: (title.otherFiles.orEmpty().size <= 12)

    fun toggleExtras(title: TitleDetail, group: String) {
        extrasToggled["${title.kind}:${title.tmdbId}/$group"] = !extrasOpen(title, group)
    }

    fun playLibraryFileAt(file: LibraryFile, queue: List<LibraryFile>, atMs: Long) {
        val repo = serverRepository ?: return
        playbackQueue = queue.map { repo.fileItemFor(it) }
        playVideo(repo.fileItemFor(file).path, ask = false)
        playbackStartMs = atMs
    }

    fun playLibraryFile(file: LibraryFile, queue: List<LibraryFile>, fromStart: Boolean = false) {
        val repo = serverRepository ?: return
        playbackQueue = queue.map { repo.fileItemFor(it) }
        playVideo(repo.fileItemFor(file).path, fromStart)
    }


    fun chooseContentFilter(filter: ContentFilter) {
        if (filter == contentFilter) return
        contentFilter = filter
        viewModelScope.launch { updateSortedList() }
    }

    fun toggleContentFilter() {
        contentFilter = when (contentFilter) {
            ContentFilter.ALL -> ContentFilter.IMAGE
            ContentFilter.IMAGE -> ContentFilter.VIDEO
            ContentFilter.VIDEO -> ContentFilter.AUDIO
            ContentFilter.AUDIO -> ContentFilter.PDF
            ContentFilter.PDF -> ContentFilter.ALL
        }
        viewModelScope.launch {
            updateSortedList()
        }
    }

    fun getFilteredFileList(): List<FileItem> = sortedFileList

    /** Phone: where each folder is scrolled to (first item, its offset), to come back to from below it or a video. */
    val folderScroll = HashMap<String, Pair<Int, Int>>()

    fun recordSelection(parentPath: String, childPath: String) {
        selectionMap[parentPath] = childPath
    }

    /** The home screen's tile [path] opens a screen of its own: the TV's Back returns to it. */
    fun leavingFrom(path: String) {
        recordSelection(currentPath, path)
        toolbarKeepsFocus = false
    }

    fun getSelection(parentPath: String): String? {
        return selectionMap[parentPath]
    }

    fun updateMatchDisplay(on: Boolean) {
        matchDisplay = on
        credentialManager.setMatchDisplay(on)
    }

    fun updateSwitchStartDelay(on: Boolean, seconds: Int = switchStartDelaySeconds) {
        switchStartDelayOn = on
        switchStartDelaySeconds = seconds
        credentialManager.setSwitchStartDelay(on, seconds)
    }

    fun updateHdrStartDelay(on: Boolean, seconds: Int = hdrStartDelaySeconds) {
        hdrStartDelayOn = on
        hdrStartDelaySeconds = seconds
        credentialManager.setHdrStartDelay(on, seconds)
    }

    fun updateRewindOnResume(on: Boolean) {
        rewindOnResume = on
        credentialManager.setRewindOnResume(on)
    }

    fun updateShowHiddenFiles(show: Boolean) {
        showHiddenFiles = show
        credentialManager.setShowHiddenFiles(show)
        currentSource?.let { loadPath(it, currentPath) }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @OptIn(ExperimentalCoilApi::class)
    fun clearThumbnailCache(context: Context) {
        context.imageLoader.diskCache?.clear()
        context.imageLoader.memoryCache?.clear()
        val thumbCacheDir = File(context.cacheDir, "thumbnails")
        if (thumbCacheDir.exists()) thumbCacheDir.deleteRecursively()
        VideoThumbnailDecoder.clearSessionCache()
    }

    fun selectSource(provider: SourceProvider, address: String) {
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            try {
                val cleanAddress = if (provider.typeId == "SMB") {
                    address.removePrefix("smb://").substringBefore("/").trim()
                } else provider.normalizeAddress(address)
                val source = MediaSource(provider.typeId, cleanAddress)
                // Ensure repository creation (and potential BaseContext init) happens off-main-thread
                val initialPath = withContext(Dispatchers.IO) {
                    provider.createRepository(cleanAddress).getInitialPath()
                }
                loadPath(source, initialPath)
                // If we successfully loaded, trigger a refresh of auth state in UI
                authStateRefreshTrigger++
            } catch (e: Exception) {
                e.printStackTrace()
                errorMessage = e.localizedMessage ?: "Failed to initialize source"
                isLoading = false
            }
        }
    }

    fun loadPath(source: MediaSource, path: String, user: String? = null, pass: String? = null, save: Boolean = false) {
        toolbarKeepsFocus = false
        currentSource = source
        currentPath = path
        metadataJobs.values.forEach { it.cancel() }
        metadataJobs.clear()
        metadataUnavailablePaths.clear()
        discardItemUpdates()

        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            errorOffline = false
            authRequiredSource = null
            authTitle = null
            
            try {
                val provider = sourceProviders.find { it.typeId == source.typeId } ?: throw Exception("Unknown source type")
                val repository = withContext(Dispatchers.IO) { provider.createRepository(source.serverAddress) }
                repository.inheritState(currentRepository)
                currentRepository = repository

                // If we're at the root level (no parent), don't show thumbnail regeneration button
                val parent = repository.getParentPath(path)
                supportsThumbnailRegeneration = parent != null && repository.supportsThumbnailRegeneration()

                if (user != null && pass != null) {
                    val authResult = repository.authenticate(user, pass)
                    if (authResult.isFailure) throw authResult.exceptionOrNull() ?: Exception("Authentication failed")
                    
                    // SMB signs in by browsing with the account's credentials (blank: guest).
                    if (source.typeId == "SMB") {
                        if (user.isBlank()) credentialManager.clearCredentials(source.serverAddress)
                        else credentialManager.saveCredentials(source.serverAddress, user.trim(), pass)
                    }
                    clearForgottenPin(source.serverAddress)
                    // Trigger UI update for auth status
                    authStateRefreshTrigger++
                }

                // Handle server-specific SSE for thumbnails
                if (repository is ServerRepository) {
                    val token = repository.getToken()
                    if (token != null) startThumbnailUpdates(source.serverAddress, token)
                }

                val result = repository.browse(path)
                // Left (Back to the source list, or another folder) while it loaded: drop it.
                if (currentSource != source || currentPath != path) return@launch
                
                if (result.isSuccess) {
                    val items = result.getOrNull() ?: emptyList()
                    
                    // Auto-save successful servers
                    provider.addServer(source.serverAddress)
                    // An SMB account that signed in joins the server's accounts.
                    if (source.typeId == "SMB" && user != null && pass != null) {
                        credentialManager.addSmbAccount(source.serverAddress, user.trim(), if (user.isBlank()) "" else pass)
                        authStateRefreshTrigger++
                    }

                    // Unified "Share level" logic
                    fileList = if (repository.getParentPath(path) != null || path != repository.getInitialPath()) {
                        listOf(FileItem("..", "UP", true)) + items
                    } else {
                        // At the Share level root, always show .. to go back to Server Selection
                        listOf(FileItem("..", "UP", true)) + items.filter { it.name != ".." }
                    }
                    updateSortedList()
                    val newLibraryType = (repository as? ServerRepository)?.libraryTypeFor(path)
                    if (newLibraryType == null || libraryListing?.libraryId != (repository as ServerRepository).libraryIdOf(path)) {
                        libraryListing = null
                        openTitle = null
                        openCollection = null
                        openUserCollection = null
                        closeMusic()
                    }
                    libraryType = newLibraryType
                    if (isLibraryView && libraryListing == null) loadLibrary()
                    loadContinueWatching()
                } else {
                    val exception = result.exceptionOrNull() ?: Exception("Unknown error")
                    if (repository.isAuthRequired(exception)) {
                        authRequiredSource = source
                    } else {
                        throw exception
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (currentSource == source) {
                    val changed = generateSequence(e as Throwable) { it.cause }
                        .filterIsInstance<com.vargon.weirdstreamer.api.CertificateChangedException>().firstOrNull()
                    errorMessage = changed?.message ?: e.localizedMessage ?: "Failed to load content"
                    errorOffline = changed == null && e is java.io.IOException
                }
            } finally {
                isLoading = false
            }
        }
    }

    fun fetchMetadata(item: FileItem) {
        val repo = currentRepository ?: return
        val path = item.path
        if (item.isDirectory || path == "UP" || (item.duration != null && item.duration > 0) ||
            metadataJobs.containsKey(path) || path in metadataUnavailablePaths) return

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = metadataPermits.withPermit { repo.getMetadata(item) }
                val updatedItem = result.getOrNull()
                if (updatedItem != null) {
                    queueItemUpdate(path) { current -> updatedItem.copy(thumbnailUrl = current.thumbnailUrl, playback = current.playback) }
                } else {
                    metadataUnavailablePaths.add(path)
                }
            } finally {
                if (metadataJobs[path] === coroutineContext.job) metadataJobs.remove(path)
            }
        }
        metadataJobs[path] = job
        job.start()
    }

    /**
     * Fetches missing video metadata for the items currently on screen, and drops queued
     * requests for items that scrolled away.
     */
    fun requestMetadataFor(visibleItems: List<FileItem>) {
        val visiblePaths = visibleItems.mapTo(HashSet()) { it.path }
        metadataJobs.keys.filter { it !in visiblePaths }.forEach { cancelMetadata(it) }
        visibleItems.forEach { item ->
            if (!item.isDirectory && isVideo(item)) fetchMetadata(item)
        }
    }

    fun cancelMetadata(path: String) {
        metadataJobs.remove(path)?.cancel()
    }

    private fun queueItemUpdate(path: String, transform: (FileItem) -> FileItem) {
        val previous = pendingItemUpdates[path]
        pendingItemUpdates[path] = if (previous == null) transform else { item -> transform(previous(item)) }
        if (pendingItemUpdates.size >= METADATA_BATCH_SIZE) {
            flushItemUpdates()
        } else if (itemUpdateFlushJob == null) {
            itemUpdateFlushJob = viewModelScope.launch {
                delay(METADATA_FLUSH_INTERVAL_MS)
                itemUpdateFlushJob = null
                flushItemUpdates()
            }
        }
    }

    private fun flushItemUpdates() {
        itemUpdateFlushJob?.cancel()
        itemUpdateFlushJob = null
        if (pendingItemUpdates.isEmpty()) return
        val updates = HashMap(pendingItemUpdates)
        pendingItemUpdates.clear()
        fileList = fileList.map { item -> updates[item.path]?.invoke(item) ?: item }
        _sortedFileList = _sortedFileList.map { item -> updates[item.path]?.invoke(item) ?: item }
    }

    private fun discardItemUpdates() {
        itemUpdateFlushJob?.cancel()
        itemUpdateFlushJob = null
        pendingItemUpdates.clear()
    }

    /** Folders opened from a folder that isn't their parent, and that folder: a library inside another's folder
     *  opens as that library (its own ID), and going up from it goes back to where it was opened. */
    private val openedFrom = mutableMapOf<String, String>()

    /** Opens a folder of the listing shown. */
    /** An unmatched tile: plays the file, or opens the folder of a show's files (loose in the library, plays the first). */
    fun openUnmatched(f: LibraryFile) {
        val source = currentSource
        if (f.dir != null && source != null) {
            unmatchedFolder = f.dir
            openedFrom[f.dir] = currentPath // Back: the posters
            currentPathDisplayName = f.name
            loadPath(source, f.dir)
        } else playLibraryFile(f, listOf(f))
    }

    // An unmatched show's folder opened from Library view: a folder, though its library shows posters.
    private var unmatchedFolder by mutableStateOf<String?>(null)
    private val inUnmatchedFolder: Boolean
        get() = unmatchedFolder?.let { currentPath == it || currentPath.startsWith("$it/") } == true

    fun openFolder(source: MediaSource, path: String) {
        if (currentPath.isNotEmpty() && !path.startsWith("$currentPath/")) openedFrom[path] = currentPath
        else openedFrom.remove(path)
        selectionMap.remove(path) // gone into, it starts from the top; gone back to, where it was
        folderScroll.remove(path)
        if ('/' !in path) enterLibrary(path)
        loadPath(source, path)
    }

    /** Where screens opened from others are scrolled to (rememberKeptGrid and rememberKeptList's), by their key. */
    val screenScroll = HashMap<String, Pair<Int, Int>>()

    /** A library is gone into (not back to): its pages start from the top. */
    private fun enterLibrary(libraryId: String) {
        libraryReturn = null
        collectionReturn = null
        userCollectionReturn = null
        collectionTitleReturn = null
        screenScroll.clear()
        lastRow.keys.removeAll { it.endsWith("|$libraryId") }
        rowFocus.keys.removeAll { "|$libraryId|" in it }
    }

    fun navigateUp() {
        val source = currentSource ?: return
        val repository = currentRepository ?: return
        
        val parent = openedFrom.remove(currentPath) ?: repository.getParentPath(currentPath)
        folderScroll.remove(currentPath) // going back into it starts from the top
        if (parent == null) {
            returnToSourceSelection()
        } else {
            // Set display name to last segment of parent path, or "/" if root
            currentPathDisplayName = getDisplayName(parent)
            loadPath(source, parent)
        }
    }

    fun returnToSourceSelection() {
        slideshows.hide()
        currentSource = null
        currentPath = ""
        folderScroll.clear()
        openedFrom.clear()
        errorMessage = null
        // A sign-in cancelled: else the browser still asks for it and opens the dialog again.
        authRequiredSource = null
        pinResetFor = null
        authTitle = null
        fileList = emptyList()
        currentPathDisplayName = null
        supportsThumbnailRegeneration = false
        libraryType = null
        libraryListing = null
        openTitle = null
        openCollection = null
        openUserCollection = null
        closeMusic()
        discardItemUpdates()
        stopThumbnailUpdates()
    }

    // ---- Accounts: each WeirdStreamer server keeps the accounts signed in to it on this device ----

    /** The username the sign-in dialog starts with: an account whose sign-in expired. */
    var authUsername by mutableStateOf<String?>(null)
        private set

    /** The server opened last, so the source list can return to its account. */
    var lastServer by mutableStateOf<String?>(null)
        private set

    /** The account in use on the current server, for the header. */
    val currentAccount: String?
        get() = currentSource?.let {
            authStateRefreshTrigger.let { _ ->
                when (it.typeId) {
                    "SERVER" -> credentialManager.getServerAccount(it.serverAddress)
                    "SMB" -> accountLabel(credentialManager.getSmbAccount(it.serverAddress))
                    else -> null
                }
            }
        }

    // WeirdStreamer servers' names, as they last said, so a server shows its name when it's offline
    private val serverNames = mutableStateMapOf<String, String>()

    /** The name a WeirdStreamer server gave itself, or null when it has none (or hasn't said). */
    fun serverName(address: String): String? =
        (serverNames[address] ?: credentialManager.getServerName(address))?.takeIf { it.isNotBlank() }

    /** Asks a WeirdStreamer server for its name (no sign-in needed), keeping what it says. */
    fun refreshServerName(address: String) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    val request = okhttp3.Request.Builder().url(address.trimEnd('/') + "/api/info").build()
                    com.vargon.weirdstreamer.api.ApiClient.quickClient().newCall(request).execute().use { response ->
                        if (response.isSuccessful) org.json.JSONObject(response.body?.string() ?: "").optString("name").trim() else null
                    }
                }.getOrNull()
            } ?: return@launch
            credentialManager.setServerName(address, name)
            serverNames[address] = name
        }
    }

    /** The header's line for an open server: its name (else its address) and the account in use. */
    fun headerLine(source: MediaSource): String {
        val name = (if (source.typeId == "SERVER") serverName(source.serverAddress) else null) ?: source.displayName()
        return name + (currentAccount?.let { " · $it" } ?: "")
    }

    /** A server's accounts on this device, for its row on the source list and in Settings. */
    fun accountsOf(provider: SourceProvider, address: String): List<CredentialManager.ServerAccount> =
        if (provider.typeId == "SMB") credentialManager.getSmbAccounts(address) else credentialManager.getServerAccounts(address)

    /** The account in use on a server: the one its row focuses. */
    fun accountInUse(provider: SourceProvider, address: String): String? =
        if (provider.typeId == "SMB") credentialManager.getSmbAccount(address) else credentialManager.getServerAccount(address)

    /** Saves a server without signing in to it; its accounts are added on its row. */
    fun addServer(provider: SourceProvider, address: String) {
        viewModelScope.launch {
            val clean = if (provider.typeId == "SMB") address.trim().removePrefix("smb://").substringBefore("/")
                else provider.normalizeAddress(address)
            if (clean.isBlank()) return@launch
            provider.addServer(clean)
            if (provider.typeId == "SERVER") withContext(Dispatchers.IO) {
                // Its certificate is kept now (the one its address check saw, else this request's),
                // and a different one is refused from then on.
                if (!com.vargon.weirdstreamer.api.ServerTrust.keepOnAdd(clean)) runCatching {
                    val request = okhttp3.Request.Builder().url(clean.trimEnd('/') + "/api/info").build()
                    com.vargon.weirdstreamer.api.ApiClient.quickClient().newCall(request).execute().close()
                }
            }
            lastServer = clean
            authStateRefreshTrigger++
        }
    }

    /**
     * An account chosen on the source list that has a PIN: asked for before it opens. [relock]: the account
     * open when the app came back from the background, asked for again before it's shown.
     */
    data class PinRequest(val provider: SourceProvider, val address: String, val username: String, val relock: Boolean = false)
    var pinRequest by mutableStateOf<PinRequest?>(null)
        private set

    // The account whose PIN was forgotten: its password's sign-in, once it works, clears the PIN.
    private var pinResetFor: Pair<String, String>? = null

    /**
     * Opens a server as one of its accounts, or asks for its password when its sign-in has expired.
     * An account with a PIN on this device asks for it first ([pinRequest]).
     */
    fun chooseServerAccount(provider: SourceProvider, address: String, username: String) {
        if (provider.typeId == "SERVER" && pins.has(address, username)) {
            pinRequest = PinRequest(provider, address, username)
            return
        }
        openAccount(provider, address, username)
    }

    /**
     * Back from the background with an account open that has a PIN on this device: what was open is
     * closed (a video, photo, document or the Guide, which would play on under the prompt) and the
     * screen covered until its PIN is given again; Cancel goes back to the source list.
     */
    private fun lockIfPinned() {
        if (pinRequest != null) return
        val source = currentSource ?: return
        if (source.typeId != "SERVER") return
        val provider = sourceProviders.firstOrNull { it.typeId == source.typeId } ?: return
        val address = source.serverAddress
        val username = credentialManager.getServerAccount(address) ?: return
        if (!pins.has(address, username)) return
        Log.i("MediaViewModel", "Back from the background: asking for the account's PIN again")
        selectedVideoPath?.let { stopPlayback(it) }
        selectedImagePath?.let { closeImage(it) }
        selectedPdfPath?.let { closePdf(it) }
        closeGuide()
        slideshows.stop()
        pinRequest = PinRequest(provider, address, username, relock = true)
    }

    /** True while the open account waits for its PIN again: the app shows nothing of it. */
    val locked: Boolean get() = pinRequest?.relock == true

    /** The PIN typed for [pinRequest]: right opens the account (or uncovers it, after the background). */
    fun pinEntered(code: String): AccountPins.Check {
        val request = pinRequest ?: return AccountPins.Check.Right
        val result = pins.check(request.address, request.username, code)
        if (result is AccountPins.Check.Right) {
            pinRequest = null
            if (!request.relock) openAccount(request.provider, request.address, request.username)
        }
        return result
    }

    /** No PIN: back on the source list (after the background, the open account is closed). */
    fun cancelPin() {
        val request = pinRequest ?: return
        pinRequest = null
        if (request.relock) returnToSourceSelection()
    }

    /** The PIN is forgotten: the account's password (or a TV's code) signs it in instead, and clears the PIN. */
    fun usePasswordInstead() {
        val request = pinRequest ?: return
        pinRequest = null
        if (request.relock) returnToSourceSelection()
        pinResetFor = request.address to request.username
        lastServer = request.address
        currentRepository = null
        askToSignIn(request.provider, request.address, request.username)
    }

    /** A sign-in worked: if it was the forgotten PIN's account, the PIN goes. */
    private fun clearForgottenPin(address: String) {
        val (server, username) = pinResetFor ?: return
        pinResetFor = null
        if (server == address && credentialManager.getServerAccount(address) == username) pins.clear(address, username)
    }

    private fun openAccount(provider: SourceProvider, address: String, username: String) {
        lastServer = address
        currentRepository = null // the account's own libraries, not the last account's
        continueItems = emptyList() // nor the last account's videos in progress
        newRows = emptyList() // or recent additions
        guideRow = null; guideOpen = null // or its Guide
        selectionMap.clear() // a fresh start, on Continue Watching
        playlistItems = emptyList(); playlistPaths = emptySet(); playlistEditing = null; actionMenu = null
        slideshows.clear()
        rowsPage = ""; lastRow.clear(); rowFocus.clear(); folderScroll.clear()
        val ready = if (provider.typeId == "SMB") credentialManager.useSmbAccount(address, username)
            else credentialManager.useServerAccount(address, username)
        if (ready) {
            authStateRefreshTrigger++
            selectSource(provider, address)
        } else askToSignIn(provider, address, username)
    }

    /** Signs another account in to a server, then opens it. */
    fun addServerAccount(provider: SourceProvider, address: String) {
        lastServer = address
        currentRepository = null
        askToSignIn(provider, address, null)
    }

    /** The sign-in dialog's title, when it's for an account chosen on the source list. */
    var authTitle by mutableStateOf<String?>(null)
        private set

    private fun askToSignIn(provider: SourceProvider, address: String, username: String?) {
        authUsername = username
        authTitle = if (username == null) "Add user" else "Sign in again"
        currentPath = if (provider.typeId == "SMB") "smb://$address/" else "" // where signing in opens
        authRequiredSource = MediaSource(provider.typeId, address)
    }

    /** The TV signed in with a code (its token is saved, as a password sign-in saves it): opens the server as that account. */
    fun signedInWithCode(source: MediaSource) {
        clearForgottenPin(source.serverAddress)
        authStateRefreshTrigger++
        loadPath(source, currentPath)
    }

    fun signOutServerAccount(provider: SourceProvider, address: String, username: String) {
        if (provider.typeId == "SMB") credentialManager.signOutSmbAccount(address, username)
        else {
            endSessions(address, listOfNotNull(credentialManager.tokenOf(address, username)))
            credentialManager.signOutServerAccount(address, username)
            pins.clear(address, username)
        }
        authStateRefreshTrigger++
    }

    /** Tells a server these sign-ins are over, so their tokens stop working there (best effort: offline, they just expire). */
    private fun endSessions(address: String, tokens: List<String>) {
        if (tokens.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val client = com.vargon.weirdstreamer.api.ApiClient.quickClient()
            for (token in tokens) runCatching {
                val request = okhttp3.Request.Builder().url(address.trimEnd('/') + "/api/auth/logout")
                    .header("Authorization", "Bearer $token")
                    .post(ByteArray(0).toRequestBody()).build()
                client.newCall(request).execute().close()
            }
        }
    }

    fun removeServer(provider: SourceProvider, address: String) {
        if (provider.typeId == "SERVER") {
            endSessions(address, credentialManager.getServerAccounts(address).mapNotNull { credentialManager.tokenOf(address, it.username) })
            credentialManager.getServerAccounts(address).forEach { pins.clear(address, it.username) }
        }
        provider.removeServer(address)
        authStateRefreshTrigger++
        if (currentSource?.serverAddress == address && currentSource?.typeId == provider.typeId) {
            returnToSourceSelection()
        }
    }

    // The server file a local copy is playing in place of, to restore the selection afterwards
    private var localPlaybackOf: String? = null

    /** A server video that has also been downloaded: play the download or stream it? (phone) */
    data class SourceChoice(val path: String, val fromStart: Boolean, val local: String)
    var sourceChoice by mutableStateOf<SourceChoice?>(null)
        private set

    /**
     * Plays a video from where the user stopped, or from the beginning with [fromStart]. When it
     * has been downloaded, the user is asked whether to play the download or stream it from the
     * server ([sourceChoice]); going on to the next video by itself doesn't ask (`ask = false`) but
     * keeps to what the last one played from: the download if there is one ([fromDownload]).
     */
    fun playVideo(path: String, fromStart: Boolean = false, ask: Boolean = true, fromDownload: Boolean = true) {
        playlistPlaying = null // playPlaylistItem sets it after this
        playlistNext = null
        val local = localCopyOf(path)
        if (local != null && ask) {
            sourceChoice = SourceChoice(path, fromStart, local)
            return
        }
        startVideo(path, fromStart, local?.takeIf { fromDownload })
    }

    /** Answers [sourceChoice]: the download (true), the server (false), or (null) cancel. */
    fun chooseSource(useDownload: Boolean?) {
        val choice = sourceChoice ?: return
        sourceChoice = null
        if (useDownload == null) {
            if (selectedVideoPath == null) playbackQueue = emptyList()
            return
        }
        startVideo(choice.path, choice.fromStart, choice.local.takeIf { useDownload })
    }

    private fun startVideo(path: String, fromStart: Boolean, local: String?) {
        com.vargon.weirdstreamer.music.MusicPlayer.pause()
        // A viewing begins here; going on to the next video keeps where it began.
        if (selectedVideoPath == null) startedInFolder = fileList.any { it.path == path } && playbackQueue.none { it.path == path }
        playbackStartMs = if (fromStart || path.startsWith("smb://")) 0L else (resumeSeconds(path) * 1000).toLong()
        localPlaybackOf = if (local != null) path else null
        selectedVideoPath = local ?: path
    }

    /** The phone player is in its picture-in-picture window (PhonePip): only the video shows. */
    var inPictureInPicture by mutableStateOf(false)

    /** Whether this viewing began from a folder or list, not Continue Watching or a title page. */
    private var startedInFolder = false

    /**
     * Plays what follows a video that reached its end: the next in the folder or queue, else the
     * show's next episode (any season, wherever it's played from). With nothing left, a viewing
     * begun in a folder runs [replay], and any other [close]. One played from the Downloads list
     * goes on to the show's next downloaded episode, else closes (it may be offline).
     */
    fun playNextAfterEnd(path: String, replay: () -> Unit, close: () -> Unit) {
        playlistEntryAt(path)?.let { entry -> playlistGoesOn(entry, path.startsWith("file://"), close); return }
        if (path.startsWith("file://") && localPlaybackOf == null) {
            val next = DownloadStore.ofLocalPath(path)?.let { DownloadStore.nextEpisode(it) }
            if (next != null) playDownload(next) else close()
            return
        }
        val current = if (path.startsWith("file://")) localPlaybackOf ?: path else path
        val videos = getVideosInCurrentFolder()
        val i = videos.indexOf(current)
        if (i != -1 && i < videos.size - 1) {
            playVideo(videos[i + 1], ask = false, fromDownload = path.startsWith("file://"))
            return
        }
        val playing = selectedVideoPath
        viewModelScope.launch {
            val next = runCatching { segmentsFor(current) }.getOrNull()?.next
            if (selectedVideoPath != playing) return@launch // left the player meanwhile
            when {
                next != null -> playContinue(next, ask = false, fromDownload = path.startsWith("file://"))
                startedInFolder -> replay()
                else -> close()
            }
        }
    }

    /** The show or movie a video is, for the player's title; null shows its file name, as does a folder viewing. */
    suspend fun playerTitleFor(path: String): String? {
        if (startedInFolder || path.startsWith("file://")) return null
        return runCatching { segmentsFor(path) }.getOrNull()?.metadata?.playerTitle
    }

    /** A partly watched video picked in folder view: the UI asks Resume or Play from start. */
    var resumeChoice by mutableStateOf<FileItem?>(null)
        private set

    /** The Continue Watching entry the choice was opened from (held on TV), which it can remove. */
    var continueChoice by mutableStateOf<ContinueItem?>(null)
        private set

    /** The entry is a My Playlist card's: it plays on through the playlist, and its Remove is the playlist's. */
    var choiceOnPlaylist by mutableStateOf(false)
        private set

    /** TV: holding a Continue Watching card asks Resume, Play from start, or Remove. */
    fun openContinueMenu(item: ContinueItem, onPlaylist: Boolean = false) {
        val repo = serverRepository ?: return
        choiceOnPlaylist = onPlaylist
        val file = repo.fileItemFor(item)
        playbackQueue = listOf(file)
        continueChoice = item
        resumeChoice = file
    }

    /**
     * TV: the Recently Added row a card was just removed from (its heading), which keeps focus, on the card that took
     * its place; null after a Continue Watching removal, whose focus the screen puts on the top row.
     */
    var removedFromRow: String? = null
        private set

    /** Answers the choice with Remove from Continue Watching (or from Recently Added, for its cards). */
    fun removeChoice() {
        removedFromRow = null
        continueChoice?.let { card ->
            if (choiceOnPlaylist) {
                val at = playlistItems.indexOfFirst { it.path == card.path }
                (playlistItems.getOrNull(at + 1) ?: playlistItems.getOrNull(at - 1))?.let {
                    rowFocus[rowKey(PLAYLIST_HEADING)] = it.path
                    removedFromRow = PLAYLIST_HEADING
                }
                removeFromPlaylist(listOf(card.path))
            } else if (card.addedAt == null) removeFromContinue(card)
            else {
                newRows.firstOrNull { (_, items) -> items.any { it.path == card.path } }?.let { (heading, items) ->
                    val at = items.indexOfFirst { it.path == card.path }
                    (items.getOrNull(at + 1) ?: items.getOrNull(at - 1))?.let { rowFocus[rowKey(heading)] = it.path }
                    removedFromRow = heading.takeIf { items.size > 1 }
                }
                removeFromNewAdditions(card)
            }
        }
        continueChoice = null
        resumeChoice = null
        continueRemovals++
    }

    /** Counts removals from the TV menu, so the screen can put focus back (the card is gone). */
    var continueRemovals by mutableIntStateOf(0)
        private set

    /** Folder view: plays a video, first asking whether to resume when it's partly watched. */
    fun openVideo(item: FileItem) {
        if (resumeSeconds(item.path) > 0) resumeChoice = item else playVideo(item.path)
    }

    /** Answers [resumeChoice]: resume, start over, or (null) cancel. */
    fun chooseResume(fromStart: Boolean?) {
        val item = resumeChoice ?: return
        val entry = continueChoice?.takeIf { choiceOnPlaylist }
        resumeChoice = null
        continueChoice = null
        if (entry != null) {
            if (fromStart != null) playPlaylistItem(entry, fromStart = fromStart)
            return
        }
        if (fromStart != null) playVideo(item.path, fromStart) else playbackQueue = emptyList()
    }

    /** Plays a download from the Downloads list, resuming where it was left. */
    fun playDownload(item: com.vargon.weirdstreamer.downloads.DownloadItem) {
        val file = item.localFile ?: return
        // The newest of what the server said (if the file is on screen) and what was played here.
        val known = (fileList + playbackQueue).firstOrNull { it.originalPath == item.sourcePath }
            ?.takeIf { serverRepository?.address == item.serverAddress }
        val resumeAt = known?.let { newestProgress(it)?.resumeAt } ?: LocalProgress.get(item.serverAddress, item.sourcePath)
            ?.takeIf { !it.ended && it.position >= Playback.MIN_RESUME_SECONDS }?.position ?: 0.0
        playbackStartMs = (resumeAt * 1000).toLong()
        localPlaybackOf = null
        selectedVideoPath = "file://$file"
    }

    /** The finished download of a server file (by its player path), as a file:// URL. */
    fun localCopyOf(path: String): String? {
        val repo = serverRepository ?: return null
        val original = getFileItemForPath(path)?.originalPath ?: return null
        return downloadOf(repo.address, original)
    }

    private fun downloadOf(server: String, original: String): String? =
        com.vargon.weirdstreamer.downloads.DownloadStore.find(server, original)
            ?.takeIf { it.state == com.vargon.weirdstreamer.downloads.DownloadItem.State.DONE }
            ?.localFile?.takeIf { java.io.File(it).exists() }?.let { "file://$it" }

    /** The server path of the video played last, so a title page comes back to its season and episode. */
    var lastPlayedFile by mutableStateOf<String?>(null)
        private set

    fun stopPlayback(lastViewedPath: String? = null) {
        val viewed = if (lastViewedPath?.startsWith("file://") == true) localPlaybackOf else lastViewedPath
        viewed?.let { recordSelection(currentPath, it) }
        viewed?.let { v -> lastPlayedFile = (playbackQueue.firstOrNull { it.path == v } ?: getFileItemForPath(v))?.originalPath }
        playbackQueue = emptyList() // else the next time from the folder would look queued
        localPlaybackOf = null
        selectedVideoPath = null
        // Back from the player, the folder selects what was played (not the toolbar, after a view toggle).
        toolbarKeepsFocus = false
        // The player's last report needs a moment to land before the new progress is fetched.
        viewModelScope.launch {
            delay(400)
            refreshProgress()
        }
    }

    fun showImage(path: String) { selectedImagePath = path }
    fun closeImage(lastViewedPath: String? = null) {
        lastViewedPath?.let { recordSelection(currentPath, it) }
        // Back from the viewer, the folder selects the last photo seen, as from the player (not
        // the toolbar, after a view toggle)
        toolbarKeepsFocus = false
        selectedImagePath = null
    }

    fun showPdf(path: String) { selectedPdfPath = path }
    fun closePdf(lastViewedPath: String? = null) {
        lastViewedPath?.let { recordSelection(currentPath, it) }
        toolbarKeepsFocus = false
        selectedPdfPath = null
    }

    private fun getActualFilename(path: String): String {
        if (path.contains("/api/media/stream?path=")) {
            val base64Path = path.substringAfter("path=").substringBefore("&")
            return try { String(Base64.decode(base64Path, Base64.NO_WRAP)) } catch (e: Exception) { path }
        }
        return path
    }

    fun getFileExtension(path: String): String {
        return getActualFilename(path).substringBefore('?').removeSuffix("/").substringAfterLast('.', "").lowercase()
    }

    fun isImage(path: String): Boolean = getFileExtension(path) in IMAGE_EXTENSIONS

    /** Whether a file is a video: as the server says (its config's formats), or on an SMB share by its extension. */
    fun isVideo(item: FileItem): Boolean = item.type?.let { it == "video" } ?: isVideo(item.path)

    // On an SMB share only the name is checked (the server reads a .ts file's first bytes), so
    // TypeScript's declaration files (.d.ts) are left out by name.
    private fun isVideo(path: String): Boolean =
        getFileExtension(path) in VIDEO_EXTENSIONS && !path.lowercase().endsWith(".d.ts")

    fun isPdf(path: String): Boolean {
        val ext = getFileExtension(path)
        return ext == "pdf"
    }

    /**
     * Returns what should be loaded as a thumbnail for [item], or null if nothing should be loaded.
     * - Server-provided thumbnails are always preferred.
     * - SMB images/videos are loaded directly (decoded/extracted by SmbFetcher/VideoThumbnailDecoder).
     * - HTTP images are loaded directly, but HTTP videos are never used as a thumbnail source, since
     *   Coil would download the entire video file just to extract one frame.
     * - Other files (PDFs, archives, ...) never trigger a network request.
     */
    fun thumbnailSourceFor(item: FileItem): String? {
        item.thumbnailUrl?.let { return it }
        if (item.isDirectory || item.path == "UP" || item.name == "..") return null
        val isSmb = item.path.startsWith("smb://")
        return when {
            isImage(item.path) -> item.path
            isSmb && isVideo(item.path) -> item.path
            else -> null
        }
    }

    fun getDisplayName(path: String): String {
        if (path.startsWith("file://")) {
            // A download: what it is, not its file in app storage.
            val file = path.removePrefix("file://")
            com.vargon.weirdstreamer.downloads.DownloadStore.items.value.firstOrNull { it.localFile == file }
                ?.let { return it.title ?: it.name }
        }
        return currentRepository?.getDisplayName(path) ?: path.substringAfterLast('/')
    }

    /** An Apple Live Photo's video (the .MOV beside the photo at [path]) in a temp file; null for other photos. */
    suspend fun liveVideoFile(path: String, context: Context): File? =
        fileList.firstOrNull { it.path == path }?.liveVideo?.let { downloadToTempFile(it, context, ".mov") }

    fun getImagesInCurrentFolder(): List<String> {
        return getFilteredFileList().filter { !it.isDirectory && isImage(it.path) }.map { it.path }
    }

    fun getVideosInCurrentFolder(): List<String> {
        if (playbackQueue.any { it.path == selectedVideoPath }) return playbackQueue.map { it.path }
        return getFilteredFileList().filter { !it.isDirectory && isVideo(it) }.map { it.path }
    }

    fun getFileItemForPath(path: String): FileItem? {
        return fileList.find { it.path == path } ?: playbackQueue.find { it.path == path }
    }

    /** A server video's preview frames, by its path: its ID changes each time a scan saves it again. */
    suspend fun fetchTrickplayInfo(item: FileItem): TrickplayInfo? =
        item.originalPath?.let { currentRepository?.getTrickplayInfo(it)?.getOrNull() }

    /**
     * Downloads [path] to a temp file of its own (viewers load neighbours at once, so names can't
     * be shared). A copy shorter than the size the listing gave is tried once more, then given up:
     * a cut-off photo would show only its top. Cancelled, it leaves no file behind.
     */
    suspend fun downloadToTempFile(path: String, context: Context, suffix: String = ".pdf"): File? = withContext(Dispatchers.IO) {
        val expected = fileList.firstOrNull { it.path == path }?.size?.takeIf { it > 0 }
        try {
            repeat(2) { attempt ->
                downloadOnce(path, context, suffix)?.let { file ->
                    if (expected == null || file.length() == expected) return@withContext file
                    Log.w("MediaViewModel", "Download of $path was cut off (${file.length()} of $expected bytes), attempt ${attempt + 1}")
                    file.delete()
                }
            }
            null
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { downloadProgress = null }
        }
    }

    private suspend fun downloadOnce(path: String, context: Context, suffix: String): File? {
        val repository = currentRepository ?: return null
        withContext(Dispatchers.Main) { downloadProgress = 0f }
        val tempFile = File.createTempFile("temp_", suffix, context.cacheDir)
        try {
            val input = repository.getInputStream(path).getOrNull() ?: return null.also { tempFile.delete() }
            input.use {
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var totalRead = 0L
                    var reported = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        totalRead += n
                        if (totalRead - reported >= 256 * 1024) {
                            reported = totalRead
                            withContext(Dispatchers.Main) { downloadProgress = totalRead.toFloat() / 1000000f }
                        }
                    }
                }
            }
            return tempFile
        } catch (e: Exception) {
            tempFile.delete()
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w("MediaViewModel", "Download of $path failed", e)
            return null
        }
    }

    fun startThumbnailUpdates(serverUrl: String, token: String) {
        stopThumbnailUpdates()
        thumbnailListener = ThumbnailUpdateListener(serverUrl, token)
        thumbnailListenerJob = viewModelScope.launch {
            thumbnailListener?.connect()
                ?.catch { e ->
                    Log.e("MediaViewModel", "Thumbnail update flow error: ${e.message}")
                }
                ?.collect { update ->
                    // Library view thumbnails are generated when a title page is first opened.
                    openTitle?.let { title -> openTitle = title.withThumbnail(update.path, update.thumbnailURL) }
                    // A file's thumbnail, or a folder's icon picture (a folder's path is its client path).
                    val target = fileList.firstOrNull { it.originalPath == update.path || it.isDirectory && it.path == update.path }
                        ?: return@collect
                    val fullThumbnailUrl = if (update.thumbnailURL.startsWith("http")) update.thumbnailURL else "${normalizedServerUrl(serverUrl)}${update.thumbnailURL}"
                    val thumbnailUrl = fullThumbnailUrl + (if ('?' in fullThumbnailUrl) "&" else "?") + "t=${System.currentTimeMillis()}"
                    queueItemUpdate(target.path) { it.copy(thumbnailUrl = thumbnailUrl) }
                }
        }
    }
    
    fun stopThumbnailUpdates() {
        thumbnailListenerJob?.cancel()
        thumbnailListenerJob = null
        thumbnailListener?.disconnect()
        thumbnailListener = null
    }
    
    fun regenerateThumbnails() {
        val repo = currentRepository ?: return
        // On the server's home screen (currentPath ""), the libraries' own pictures
        if (!repo.supportsThumbnailRegeneration()) return
        
        viewModelScope.launch {
            isLoading = true
            val result = repo.regenerateThumbnails(currentPath)
            isLoading = false
            if (result.isFailure) errorMessage = "Failed to regenerate thumbnails: ${result.exceptionOrNull()?.message}"
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopThumbnailUpdates()
    }

    companion object {
        private val NATURAL_TOKEN_REGEX = Regex("(\\d+)|(\\D+)")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "jfif", "heif", "heic")
        // SMB shares' videos (the server's files say what they are)
        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "asf", "m4v", "mpg", "mpeg", "3gp", "3gpp", "ts", "mp2", "divx", "xvid", "iso")
        private const val METADATA_BATCH_SIZE = 12
        private const val METADATA_FLUSH_INTERVAL_MS = 500L
        private const val METADATA_CONCURRENCY = 4
    }
}

/** The poster grid's focused title and scroll position in a library. */
data class LibraryReturn(val libraryId: String, val titleKey: String, val index: Int, val offset: Int)

/** [this] with [path]'s thumbnail set, or [this] itself when [path] isn't one of its files. */
private fun TitleDetail.withThumbnail(path: String, thumbnailUrl: String): TitleDetail {
    var changed = false
    fun List<LibraryFile>.update() = map { file ->
        if (file.path == path && file.thumbnailUrl != thumbnailUrl) {
            changed = true
            file.copy(thumbnailUrl = thumbnailUrl)
        } else file
    }
    val updated = copy(
        files = files?.update(),
        otherFiles = otherFiles?.update(),
        seasons = seasons?.map { season ->
            season.copy(episodes = season.episodes.map { it.copy(files = it.files.update()) })
        }
    )
    return if (changed) updated else this
}

/** How an account is shown: its username, or Guest for SMB guest access. */
fun accountLabel(username: String) = username.ifEmpty { "Guest" }
