package com.vargon.weirdstreamer.repository

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.util.Base64
import okhttp3.Request
import com.vargon.weirdstreamer.CredentialManager
import com.vargon.weirdstreamer.api.ApiClient
import com.vargon.weirdstreamer.api.ApiService
import com.vargon.weirdstreamer.api.models.StreamProgress
import com.vargon.weirdstreamer.api.models.ContinueItem
import com.vargon.weirdstreamer.api.models.MediaSegments
import com.vargon.weirdstreamer.api.models.AutoSkipRequest
import com.vargon.weirdstreamer.api.models.PlaybackSync
import com.vargon.weirdstreamer.api.models.SyncedPlayback
import com.vargon.weirdstreamer.api.models.WatchedRequest
import com.vargon.weirdstreamer.api.models.LibraryFile
import com.vargon.weirdstreamer.api.models.LibraryListing
import com.vargon.weirdstreamer.api.models.LoginRequest
import com.vargon.weirdstreamer.api.models.PairingClaim
import com.vargon.weirdstreamer.api.models.PairingCode
import com.vargon.weirdstreamer.api.models.PairingStatus
import com.vargon.weirdstreamer.api.models.TitleDetail
import com.vargon.weirdstreamer.api.models.TrickplayInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.InputStream

class ServerRepository(
    private val serverUrl: String,
    private val credentialManager: CredentialManager
) : MediaRepository {
    
    private val apiService: ApiService = ApiClient.create(serverUrl, credentialManager)
    /** The address for building media URLs (thumbnails, streams, trickplay frames). */
    private val requestBase = normalizedServerUrl(serverUrl)

    private var shareMap = mutableMapOf<String, String>()
    // Library ID -> "movie" or "tv", learned from the root listing and browse responses
    private var libraryTypes = mutableMapOf<String, String>()
    override suspend fun inheritState(other: MediaRepository?) {
        (other as? ServerRepository)?.let { previous ->
            shareMap = previous.shareMap
            libraryTypes = previous.libraryTypes
        }
    }

    /** The library a browse path is in: its first segment. */
    fun libraryIdOf(path: String): String = path.substringBefore("/")

    /** "movie" or "tv" when [path] is inside a library with a type, else null. */
    fun libraryTypeFor(path: String): String? = if (path.isEmpty()) null else libraryTypes[libraryIdOf(path)]

    fun libraryName(libraryId: String): String = shareMap[libraryId] ?: libraryId

    /** Server-relative artwork/thumbnail URLs as absolute URLs. */
    /**
     * Every video under a folder (browse path), for downloading a whole folder or show: its own
     * videos and those of its subfolders, up to [limit].
     */
    suspend fun videosUnder(path: String, limit: Int = 5000): List<FileItem> {
        val found = mutableListOf<FileItem>()
        val pending = ArrayDeque(listOf(path))
        while (pending.isNotEmpty() && found.size < limit) {
            val items = browse(pending.removeFirst()).getOrNull() ?: continue
            items.forEach { item ->
                when {
                    item.isDirectory && item.path != "UP" && item.name != ".." -> pending.add(item.path)
                    !item.isDirectory && item.type == "video" -> found.add(item)
                }
            }
        }
        return found.take(limit)
    }

    /** The server's API, for the admin settings screens. */
    val api: ApiService get() = apiService

    val address: String get() = serverUrl

    /** What [path] (a server path) would download as, for the quality dialog's estimate. */
    suspend fun downloadOptions(path: String): com.vargon.weirdstreamer.api.models.DownloadOptions? = runCatching {
        apiService.downloadOptions(Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)).body()
    }.getOrNull()

    /** A file's container, video, audio and subtitle tracks; null when the server can't say. */
    suspend fun codecs(path: String): com.vargon.weirdstreamer.api.models.CodecsInfo? = runCatching {
        apiService.getCodecs(Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)).body()
    }.getOrNull()

    /** Who the saved login is, from its token's claims: username and whether they're an admin. */
    fun signedInAs(): Pair<String?, Boolean> {
        val token = credentialManager.getServerToken(serverUrl) ?: return null to false
        return runCatching {
            val payload = token.split(".")[1]
            val json = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            val claims = com.google.gson.JsonParser.parseString(json).asJsonObject
            claims.get("username")?.asString to (claims.get("is_admin")?.asBoolean ?: false)
        }.getOrDefault(null to false)
    }

    fun absoluteUrl(url: String?): String? = url?.let { if (it.startsWith("http")) it else "$requestBase$it" }

    /** A Library-view file as a playable [FileItem] (stream URL path, like browse items). */
    fun fileItemFor(file: LibraryFile): FileItem = FileItem(
        name = file.name,
        path = getStreamUrl(file.path),
        isDirectory = false,
        type = "video",
        size = file.size,
        thumbnailUrl = absoluteUrl(file.thumbnailUrl),
        duration = file.duration,
        originalPath = file.path,
        id = file.id,
        playback = file.playback
    )

    private fun encode(path: String) = Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)

    /**
     * Tells the server where the player is in [originalPath], for its admin Streams page and the
     * user's progress; [ended] when it played to the end, [discTitle] for discs (0: main title).
     */
    suspend fun reportPlayback(originalPath: String, positionSeconds: Double, paused: Boolean, ended: Boolean = false,
                               discTitle: Int = 0) = withContext(Dispatchers.IO) {
        runCatching {
            apiService.reportStreamProgress(StreamProgress(encode(originalPath), positionSeconds, paused, ended, discTitle))
        }
    }

    /** Marks server files watched or unwatched, or a whole title by [library], [kind] and [tmdbId]. */
    suspend fun setWatched(originalPaths: List<String>, watched: Boolean, library: String? = null, kind: String? = null,
                           tmdbId: Int? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.setWatched(WatchedRequest(originalPaths.map(::encode), watched, library, kind, tmdbId))
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    /** A video's intro and credits (by its library path), or null when the server can't say. */
    /** [playlist]: played from My Playlist, whose next entry is then the reply's next. */
    suspend fun segments(originalPath: String, playlist: Boolean = false): MediaSegments? = withContext(Dispatchers.IO) {
        runCatching { apiService.getSegments(encode(originalPath), if (playlist) 1 else null).body() }.getOrNull()
    }

    /** Pictures for the screensaver, but not from the libraries of [skip]; null when the server can't say. */
    suspend fun screensaver(skip: Set<String>): com.vargon.weirdstreamer.api.models.ScreensaverReply? = withContext(Dispatchers.IO) {
        runCatching { apiService.getScreensaver(skip.joinToString(",")).body() }.getOrNull()
    }

    /** Who's on screen when in a video, or null. */
    suspend fun scenes(originalPath: String): com.vargon.weirdstreamer.api.models.VideoScenes? = withContext(Dispatchers.IO) {
        runCatching { apiService.getScenes(encode(originalPath)).body() }.getOrNull()
    }

    /** A video's preview frames by its path (none: an empty list); their addresses are the server's. */
    suspend fun trickplayOf(originalPath: String): List<com.vargon.weirdstreamer.api.models.TrickplayFrame> = withContext(Dispatchers.IO) {
        runCatching { apiService.getTrickplayByPath(encode(originalPath)).body()?.frames }.getOrNull().orEmpty()
    }

    /** A client path as requests send it. */
    fun encoded(originalPath: String): String = encode(originalPath)

    /** The [count] episodes after a video (by its library path), in order; none for a movie or the last episode. */
    suspend fun upcoming(originalPath: String, count: Int): List<ContinueItem> = withContext(Dispatchers.IO) {
        apiService.upcoming(encode(originalPath), count).body()?.episodes.orEmpty()
    }

    /** Has the players skip a show's intros and credits by themselves (or not). */
    suspend fun setAutoSkip(tmdbId: Int, on: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.setAutoSkip(AutoSkipRequest(tmdbId, on))
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    // ---- The Guide (docs/GUIDE.md); libraryId: a library's own Guide, null the home screen's ----

    /** Whether there's a Guide to show: the home screen's, or [libraryId]'s. */
    suspend fun guideAvailable(libraryId: String? = null): Boolean = withContext(Dispatchers.IO) {
        runCatching { apiService.guideAvailable(libraryId).body()?.available == true }.getOrDefault(false)
    }

    /** The grid: [hours] from [from] (Unix ms; null: the current half hour). */
    suspend fun guideListings(libraryId: String?, hours: Double = 3.5, from: Long? = null): Result<com.vargon.weirdstreamer.api.models.GuideListings> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.guideListings(libraryId, hours, from)
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception("Server error: ${r.code()}")
        }
    }

    suspend fun guideNow(channel: Int, libraryId: String?): Result<com.vargon.weirdstreamer.api.models.GuideNow> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.guideNow(channel, libraryId)
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception(if (r.code() == 503) "This channel isn't planned yet" else "Server error: ${r.code()}")
        }
    }

    /** Marks the program that started at [start] on [channel] watched (it played to its end). */
    suspend fun guideWatched(channel: Int, libraryId: String?, start: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.guideWatched(channel, libraryId, start)
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    /** Reports a voice-over heard said wrong, for the tester's list. */
    suspend fun reportVoiceOver(channel: Int, line: String, announcer: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.reportVoiceOver(mapOf("channel" to channel, "line" to line, "announcer" to announcer))
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    /** The Weather channel's forecast (the server reads it at most every 10 minutes). */
    suspend fun guideWeather(): Result<com.vargon.weirdstreamer.api.models.GuideWeather> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.guideWeather()
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception("Server error: ${r.code()}")
        }
    }

    /** A weather condition's icon, [width] pixels square, white. */
    fun weatherIconUrl(name: String, width: Int = 256): String = "$requestBase/api/guide/weather/icon?name=$name&w=$width"

    /** The area's radar image (a new address every 5 minutes, so it's fetched again). */
    fun weatherRadarUrl(now: Long): String = "$requestBase/api/guide/weather/radar?v=${now / 300_000}"

    /** The Weather channel's regional or national map ([path] from the weather reply), [width] pixels wide. */
    fun weatherMapUrl(path: String, width: Int = 1280): String = "$requestBase$path&w=$width"

    /** A channel's logo [width] pixels wide in [color] ("rrggbb"), transparent around it. */
    fun guideLogoUrl(channel: com.vargon.weirdstreamer.api.models.GuideChannel, width: Int, color: String = "ffffff"): String =
        "$requestBase${channel.logo}&w=$width&color=$color"

    /** A file's stream by its client path: the original, or with [query] (transcode=…, start=…). */
    fun streamUrlFor(clientPath: String, query: String = ""): String = getStreamUrl(clientPath) + query

    /** Videos in progress, most recent first, in [libraryId] or every library. */
    suspend fun continueWatching(libraryId: String? = null): Result<List<ContinueItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.continueWatching(libraryId)
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception("Server error: ${r.code()}")
        }
    }

    /** The videos that arrived last in [libraryId]; empty where showNewAdditions is off. */
    suspend fun newAdditions(libraryId: String): Result<List<ContinueItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.newAdditions(libraryId)
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception("Server error: ${r.code()}")
        }
    }

    /** The home screen's: the videos that arrived last in each library that shows there. */
    suspend fun newAdditionsByLibrary(): Result<List<com.vargon.weirdstreamer.api.models.LibraryAdditions>> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.newAdditionsByLibrary()
            r.body()?.takeIf { r.isSuccessful } ?: throw Exception("Server error: ${r.code()}")
        }
    }

    suspend fun removeFromContinue(originalPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { apiService.removeFromContinue(encode(originalPath)); Unit }
    }

    /** Takes a video off this account's Recently Added (others still see it). */
    suspend fun removeFromNewAdditions(originalPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.removeFromNewAdditions(encode(originalPath))
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    /** Sends progress recorded offline; the server keeps whichever report is newer. */
    suspend fun syncPlayback(items: List<SyncedPlayback>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val r = apiService.syncPlayback(PlaybackSync(items))
            if (!r.isSuccessful) throw Exception("Server error: ${r.code()}")
        }
    }

    /** A continue-watching entry as a playable [FileItem]. */
    fun fileItemFor(item: ContinueItem): FileItem = FileItem(
        name = item.name,
        path = getStreamUrl(item.path),
        isDirectory = false,
        type = if (item.track != null) "audio" else "video",
        size = item.size,
        thumbnailUrl = absoluteUrl(item.thumbnailUrl),
        duration = item.duration,
        originalPath = item.path,
        id = item.id,
        playback = item.playback
    )

    suspend fun library(libraryId: String): Result<LibraryListing> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getLibrary(libraryId)
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception("Server error: ${response.code()}"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun libraryTitle(libraryId: String, kind: String, tmdbId: Int): Result<TitleDetail> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getLibraryTitle(libraryId, kind, tmdbId)
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception("Server error: ${response.code()}"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun libraryCollection(libraryId: String, id: Int): Result<com.vargon.weirdstreamer.api.models.CollectionDetail> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getLibraryCollection(libraryId, id)
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception("Server error: ${response.code()}"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun browse(path: String): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.browse(path)
            if (response.isSuccessful) {
                val directory = response.body()
                if (directory != null) {
                    val items = mutableListOf<FileItem>()
                    val cacheVersion = credentialManager.getThumbnailCacheVersion(serverUrl, path)
                    
                    directory.libraryType?.let { if (path.isNotEmpty()) libraryTypes[libraryIdOf(path)] = it }
                    directory.dirs?.forEachIndexed { index, dir ->
                        if (!dir.id.contains("/") && !dir.name.contains("/")) {
                            shareMap[dir.id] = dir.name
                            dir.libraryType?.let { libraryTypes[dir.id] = it }
                        }
                        items.add(FileItem(name = dir.name, path = dir.id, isDirectory = true, fixable = dir.fixable,
                            thumbnailUrl = dir.thumbnailUrl?.let { if (it.startsWith("http")) it else "$requestBase$it" },
                            libraryType = if (path.isEmpty()) dir.libraryType else null, libraryOrder = index))
                    }
                    
                    directory.items?.forEach { mediaItem ->
                        val streamingPath = getStreamUrl(mediaItem.path)
                        items.add(
                            FileItem(
                                name = mediaItem.name,
                                path = streamingPath,
                                isDirectory = false,
                                size = mediaItem.size,
                                mimeType = mediaItem.mimeType,
                                type = mediaItem.type,
                                liveVideo = mediaItem.liveVideo?.let { getStreamUrl(it) },
                                thumbnailUrl = mediaItem.thumbnailUrl?.let { 
                                    val baseUrl = if (it.startsWith("http")) it else "$requestBase$it"
                                    if (cacheVersion > 0) baseUrl + (if ('?' in baseUrl) "&" else "?") + "c=$cacheVersion" else baseUrl
                                },
                                duration = mediaItem.duration,
                                width = mediaItem.width,
                                height = mediaItem.height,
                                originalPath = mediaItem.path,
                                id = mediaItem.id,
                                format = mediaItem.format,
                                music = mediaItem.music,
                                playback = mediaItem.playback
                            )
                        )
                    }
                    Result.success(items)
                } else Result.failure(Exception("Empty response"))
            } else Result.failure(Exception("Server error: ${response.code()}"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun getMetadata(item: FileItem): Result<FileItem> = withContext(Dispatchers.IO) {
        try {
            val path = item.path
            // Check if this is a streaming URL and extract original path
            val actualPath = if (path.contains("/api/media/stream?path=")) {
                try {
                    val encodedPath = path.substringAfter("path=").substringBefore("&")
                    String(Base64.decode(encodedPath, Base64.NO_WRAP))
                } catch (e: Exception) { path }
            } else path

            // Use Base64 encoding for the path when calling metadata API, matching stream API requirements
            val encodedPathForApi = Base64.encodeToString(actualPath.toByteArray(), Base64.NO_WRAP)
            val response = apiService.getMetadata(encodedPathForApi)
            if (response.isSuccessful) {
                val mediaItem = response.body()
                if (mediaItem != null) {
                    val streamingPath = getStreamUrl(mediaItem.path)
                    
                    Result.success(
                        FileItem(
                            name = mediaItem.name,
                            path = streamingPath,
                            isDirectory = false,
                            size = mediaItem.size,
                            mimeType = mediaItem.mimeType,
                            type = mediaItem.type,
                            liveVideo = mediaItem.liveVideo?.let { getStreamUrl(it) },
                            thumbnailUrl = item.thumbnailUrl,
                            duration = mediaItem.duration,
                            width = mediaItem.width,
                            height = mediaItem.height,
                            originalPath = mediaItem.path,
                            id = mediaItem.id
                        )
                    )
                } else Result.failure(Exception("Empty body"))
            } else Result.failure(Exception("Metadata failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override suspend fun authenticate(username: String?, password: String?): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (username.isNullOrBlank() || password.isNullOrBlank()) return@withContext Result.failure(Exception("Required"))
            val response = apiService.login(LoginRequest(username, password))
            if (response.isSuccessful && response.body() != null) {
                credentialManager.saveServerToken(serverUrl, response.body()!!.token, response.body()!!.expiresAt)
                credentialManager.addApiServer(serverUrl)
                Result.success(true)
            } else if (response.code() == 429) {
                // Too many wrong passwords: the server says how long to wait (Retry-After, or
                // retry_after in the body, in seconds)
                val seconds = response.headers()["Retry-After"]?.toIntOrNull()
                    ?: runCatching { org.json.JSONObject(response.errorBody()?.string() ?: "").optInt("retry_after") }.getOrNull()
                    ?: 0
                Result.failure(Exception("Too many failed attempts. Try again ${retryWait(seconds)}."))
            } else Result.failure(Exception(if (response.code() == 401) "Wrong username or password." else "Login failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    override fun getStreamUrl(path: String): String {
        val encodedPath = Base64.encodeToString(path.toByteArray(), Base64.NO_WRAP)
        return "$requestBase/api/media/stream?path=$encodedPath&auto-transcode=0"
    }
    
    override fun getThumbnailUrl(path: String): String? = null

    override fun getDisplayName(path: String): String {
        if (path.isEmpty()) return "/"
        shareMap[path]?.let {
            return it
        }
        return if (path.contains("/api/media/stream?path=")) {
            try {
                val encodedPath = path.substringAfter("path=").substringBefore("&")
                String(Base64.decode(encodedPath, Base64.NO_WRAP)).substringAfterLast('/')
            } catch (e: Exception) { "stream" }
        } else path.substringAfterLast('/')
    }

    override suspend fun getInputStream(path: String): Result<InputStream> = withContext(Dispatchers.IO) {
        try {
            val actualPath = if (path.contains("/api/media/stream?path=")) {
                try {
                    val encodedPath = path.substringAfter("path=").substringBefore("&")
                    String(Base64.decode(encodedPath, Base64.NO_WRAP))
                } catch (_: Exception) { path }
            } else path
            val encodedPath = Base64.encodeToString(actualPath.toByteArray(), Base64.NO_WRAP)
            val response = apiService.stream(encodedPath)
            if (response.isSuccessful && response.body() != null) Result.success(response.body()!!.byteStream())
            else Result.failure(Exception("Stream failed"))
        } catch (e: Exception) { Result.failure(e) }
    }

    // Admins only: the server refuses everyone else
    override fun supportsThumbnailRegeneration(): Boolean = signedInAs().second
    override suspend fun regenerateThumbnails(path: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.regenerateThumbnails(encode(path))
            if (response.isSuccessful) {
                credentialManager.incrementThumbnailCacheVersion(serverUrl, path)
                Result.success(true)
            } else Result.failure(Exception("Failed"))
        } catch (e: Exception) { Result.failure(e) }
    }

    override suspend fun getTrickplayInfo(originalPath: String): Result<TrickplayInfo> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getTrickplayByPath(encode(originalPath))
            if (response.isSuccessful && response.body() != null) {
                val info = response.body()!!
                // Prepend server URL to frame URLs if they are relative
                val absoluteFrames = info.frames.map { frame ->
                    if (frame.url.startsWith("http")) frame
                    else frame.copy(url = "$requestBase${if (frame.url.startsWith("/")) "" else "/"}${frame.url}")
                }
                Result.success(info.copy(frames = absoluteFrames))
            } else {
                Result.failure(Exception("Trickplay not found"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun isAuthRequired(exception: Throwable): Boolean = exception.message?.contains("401") == true
    
    override fun getInitialPath(): String = ""
    
    override fun getParentPath(currentPath: String): String? {
        if (currentPath.isEmpty()) return null
        return currentPath.substringBeforeLast("/", "")
    }
    
    fun getToken(): String? = credentialManager.getServerToken(serverUrl)

    // ---- Signing a TV in with a code ----

    /** A new code for this TV to show (POST /api/auth/pairing). */
    suspend fun createPairing(): Result<PairingCode> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.createPairing()
            val body = response.body()
            when {
                response.isSuccessful && body != null -> Result.success(body)
                response.code() == 429 -> Result.failure(Exception(response.errorMessage() ?: "Too many codes asked for. Trying again shortly."))
                else -> Result.failure(Exception(response.errorMessage() ?: "Couldn't get a code (${response.code()})"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Whether the code this TV shows has been entered yet (GET /api/auth/pairing/{code}). */
    suspend fun pollPairing(code: String): Result<PairingStatus> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.pollPairing(code)
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception(response.errorMessage() ?: "Request failed (${response.code()})"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Signs in with the token an approved code brought, kept as a password sign-in keeps its own:
     * its expiry is the token's (a JWT's `exp` claim, which the login response's expires_at is).
     */
    fun signInWithToken(token: String) {
        val expiresAt = runCatching {
            val claims = Base64.decode(token.split(".")[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            org.json.JSONObject(String(claims)).optLong("exp")
        }.getOrNull()?.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000 + 7 * 24 * 3600)
        credentialManager.saveServerToken(serverUrl, token, expiresAt)
        credentialManager.addApiServer(serverUrl)
    }

    /** Signs the TV showing [code] in as this account (POST /api/pairing/claim); the failure is the server's message. */
    suspend fun claimPairing(code: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.claimPairing(PairingClaim(code))
            if (response.isSuccessful) Result.success(Unit)
            else Result.failure(Exception(response.errorMessage() ?: when (response.code()) {
                404 -> "That code is unknown, expired or already used."
                429 -> "Too many tries. Wait a moment and try again."
                else -> "Request failed (${response.code()})"
            }))
        } catch (e: Exception) {
            Result.failure(Exception(e.localizedMessage ?: "Couldn't reach the server"))
        }
    }

    private fun retrofit2.Response<*>.errorMessage(): String? = runCatching {
        org.json.JSONObject(errorBody()?.string() ?: "").optString("message").ifBlank { null }
    }.getOrNull()
}

/** A TV's sign-in code as the server takes it: upper case, without spaces or hyphens. */
fun normalizePairingCode(input: String): String =
    input.uppercase().filterNot { it.isWhitespace() || it == '-' }

/** When a locked-out login can be tried again, as the web shows it: "in 4m 10s", "in 30s", or "later" if unknown. */
internal fun retryWait(seconds: Int): String = when {
    seconds <= 0 -> "later"
    seconds >= 60 -> "in ${seconds / 60}m ${seconds % 60}s"
    else -> "in ${seconds}s"
}

/**
 * A server address as requests are made to it: lower-case scheme and host, no default port and no
 * trailing slash ("Https://Host:443/" becomes "https://host"). OkHttp rewrites request URLs this
 * way, and Coil only fetches lower-case http(s), so URLs built from the address as typed (say, for
 * a reverse proxy on 443) can fail to load or to find their sign-in.
 */
fun normalizedServerUrl(address: String): String =
    address.trim().toHttpUrlOrNull()?.toString()?.trimEnd('/') ?: address

class ServerSourceProvider(
    private val credentialManager: CredentialManager
) : SourceProvider {
    override val typeId: String = "SERVER"
    override val displayName: String = "WeirdStreamer Server"
    override val addressLabel: String = "Server URL"
    override val addressPlaceholder: String = "myserver or https://myserver:9000"
    override val addressHint: String = "Without http:// or https://, the server is asked which it uses; without a port too, ports $DEFAULT_PORT, 443, 80 and 8080 are tried."

    /**
     * "myserver" becomes the first address a WeirdStreamer server answers on, in [PROBE_PORTS]
     * order, https before http on each (an https server also answers plain http, with an error, so
     * an answer alone can't tell). All are tried at once, so it takes a few seconds at most.
     * "myserver:9100" tries https and http on that port. An address with a scheme is used as typed (saved
     * servers come back through here when opened).
     */
    override suspend fun checkAddress(address: String): AddressCheck = withContext(Dispatchers.IO) {
        val typed = address.trim().trimEnd('/')
        if (typed.contains("://")) return@withContext AddressCheck(typed, null)
        val candidates = if (hasPort(typed)) listOf("https://$typed", "http://$typed")
        else PROBE_PORTS.flatMap { port ->
            when (port) {
                443 -> listOf("https://$typed")
                80 -> listOf("http://$typed")
                else -> listOf("https://$typed:$port", "http://$typed:$port")
            }
        }
        val client = ApiClient.probeClient()
        val answers = coroutineScope { candidates.map { async { probe(client, it) } }.awaitAll() }
        // A WeirdStreamer server first; else anything that answered (a proxy hiding /api/info).
        val found = candidates.indices.firstOrNull { answers[it] == Probe.WEIRDSTREAMER }
            ?: candidates.indices.firstOrNull { answers[it] == Probe.OTHER }
        if (found != null) AddressCheck(candidates[found], true)
        else AddressCheck(if (hasPort(typed)) "https://$typed" else "https://$typed:$DEFAULT_PORT", false)
    }

    private enum class Probe { WEIRDSTREAMER, OTHER, NONE }

    /** Whether [base] answers, and as a WeirdStreamer server (its /api/info names it). */
    private fun probe(client: okhttp3.OkHttpClient, base: String): Probe = runCatching {
        client.newCall(Request.Builder().url("$base/api/info").build()).execute().use { r ->
            val named = r.isSuccessful && runCatching { org.json.JSONObject(r.body?.string().orEmpty()).has("name") }.getOrDefault(false)
            if (named) Probe.WEIRDSTREAMER else Probe.OTHER
        }
    }.getOrDefault(Probe.NONE)

    private fun hasPort(hostPort: String): Boolean {
        val afterBracket = hostPort.substringAfterLast(']') // [ipv6]:port
        val colon = afterBracket.lastIndexOf(':')
        if (colon < 0) return false
        if (!hostPort.startsWith("[") && hostPort.count { it == ':' } > 1) return false // bare IPv6
        return afterBracket.substring(colon + 1).let { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    companion object {
        const val DEFAULT_PORT = 9000
        /** The ports tried for an address without one, in order of preference. */
        val PROBE_PORTS = listOf(DEFAULT_PORT, 443, 80, 8080)
    }
    override fun getServers(): List<String> = credentialManager.getApiServers().toList()
    override fun addServer(address: String) { credentialManager.addApiServer(address) }
    override fun removeServer(address: String) { credentialManager.removeApiServer(address) }
    override fun createRepository(serverAddress: String): MediaRepository = ServerRepository(serverAddress, credentialManager)
}
