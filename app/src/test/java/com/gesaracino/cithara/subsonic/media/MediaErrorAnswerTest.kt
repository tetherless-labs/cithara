package com.gesaracino.cithara.subsonic.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.signature.ObjectKey
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioWriter
import com.gesaracino.cithara.util.FolderTransferOutcome
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * MEDIA-002, discovery for F-03 (SUB-ERR-002, SUB-ERR-004): what a Subsonic error answered with
 * HTTP 200 leaves in each place that takes a `stream`, `download` or `getCoverArt` answer.
 *
 * One test per sink, each through the real classes (the player's data-source factories of
 * `DownloadUtil`, Media3's `DownloadManager` over the real download cache, `ExternalAudioWriter`,
 * Glide with the real `IPv6StringLoader`, the real `AlbumArtContentProvider`) and a MockWebServer
 * playing the server. A test states the correct behaviour: the error is refused (an exception,
 * nothing stored, nothing handed on) and the next request of the same item goes to the server
 * again. A sink that already does so passes; a sink that stores the error is ignored with the
 * finding id and the task that fixes it (MEDIA-003 for playback, the streaming cache and in-app
 * downloads, MEDIA-004 for the Glide cache, the cover provider and folder downloads).
 *
 * Every sink is fed the same three answers, all with status 200:
 * - an XML error with an audio (or image) content type,
 * - a JSON error with an audio (or image) content type,
 * - an XML error with `text/xml`, which is what the specification says a server sends
 *   (`Endpoints/stream.md:36`).
 *
 * The bodies are shaped after the specification (`Responses/error.md`); the real servers' answers
 * are not recorded yet, and their recordings replace these when they exist. Assertion messages name
 * the variant and the sink, never an address, a request line or a cache key: the cache keys and
 * request lines carry the test credentials.
 *
 * Robolectric notes: the test thread is the main thread, and Glide's futures and the cover
 * provider (which waits on one) refuse to block it, so those calls run on a worker thread, as they
 * do in the app. `DownloadUtil` keeps its caches in statics, which [resetDownloadUtil] releases
 * between tests. `ExternalAudioWriter` writes through a document tree, here [FolderDocumentsProvider].
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class MediaErrorAnswerTest {
    private val mock = MockWebServer()

    // The answers to give, by the item's `id` parameter, in order. An id with none left gets a 599.
    private val answers = ConcurrentHashMap<String, ConcurrentLinkedQueue<MockResponse>>()
    private val served = ConcurrentHashMap<String, AtomicInteger>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context get() = App.getContext()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.requestUrl?.queryParameter("id").orEmpty()
                served.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                return answers[id]?.poll() ?: MockResponse.Builder().code(599).body("no answer prepared").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        // The saved entry of the server the folder downloads of this test are for.
        runBlocking(Dispatchers.IO) { AppDatabase.getInstance().serverDao().insert(subsonic.server().copy(serverId = "server-1")) }
        resetDownloadUtil()
        Glide.tearDown()
    }

    @After
    fun tearDown() {
        runBlocking(Dispatchers.IO) { AppDatabase.getInstance().serverDao().delete(subsonic.server().copy(serverId = "server-1")) }
        resetDownloadUtil()
        Glide.tearDown()
        mock.shutdown()
    }

    // --- playback ---

    @Test
    fun playback_streamingCacheOff_refusesAnErrorAnswerSentAsAudio() {
        // The player's data source when the streaming cache is set to 0 (DynamicMediaSourceFactory):
        // the HTTP chain behind the read-only download cache. What it opens is what the extractor reads.
        // A control first: real audio must pass, so that a pass of this test is not a broken harness.
        serve("play-control", audioAnswer())
        val control = readAll(DownloadUtil.getUpstreamDataSourceFactory(context), streamUri("play-control"))
        assertTrue("Harness check: real audio must play through the data source (opened=${control.opened}, ${control.bytes} bytes)", control.opened && control.bytes == AUDIO.size)

        val problems = mutableListOf<String>()
        for ((index, variant) in variants("audio/mpeg").withIndex()) {
            val id = "play-$index"
            serve(id, answer(variant))
            val first = readAll(DownloadUtil.getUpstreamDataSourceFactory(context), streamUri(id))
            if (first.opened) problems += "${variant.label}: the data source delivered the error answer as audio (${first.bytes} bytes)"
        }
        assertNoProblems("playback without the streaming cache", problems)
    }

    // --- the streaming cache ---

    @Test
    fun streamingCache_doesNotKeepAnErrorAnswerSentAsAudio() {
        // The player's data source with the streaming cache on (the default, 256 MB).
        val problems = mutableListOf<String>()
        val cache = DownloadUtil.getStreamingCacheForPreload(context)

        // A control first: real audio must play and be cached, so that a pass of this test is not a broken harness.
        serve("cache-control", audioAnswer())
        val control = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("cache-control"))
        val controlStored = cache.keys.sumOf { key -> cachedBytes(cache, key) }
        assertTrue(
            "Harness check: real audio must play and be cached (opened=${control.opened}, ${control.bytes} bytes, $controlStored cached)",
            control.opened && control.bytes == AUDIO.size && controlStored == AUDIO.size.toLong(),
        )

        for ((index, variant) in variants("audio/mpeg").withIndex()) {
            val id = "cache-$index"
            val uri = streamUri(id)
            serve(id, answer(variant))
            val keysBefore = cache.keys.toSet()
            val first = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)
            if (first.opened) problems += "${variant.label}: the player's data source delivered the error answer as audio (${first.bytes} bytes)"

            // Whatever key the chain used (the keys carry the test credentials, so they are not printed).
            val stored = (cache.keys - keysBefore).sumOf { key -> cachedBytes(cache, key) }
            if (stored > 0) problems += "${variant.label}: the streaming cache stored the error answer as the song's audio ($stored bytes)"

            // The next play of the same song, when the server has it again, must ask the server.
            serve(id, audioAnswer())
            val before = requestsFor(id)
            val second = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)
            if (requestsFor(id) == before) {
                problems += "${variant.label}: the next play was answered from the cache without asking the server (${second.bytes} bytes)"
            } else if (!second.opened || second.bytes != AUDIO.size) {
                problems += "${variant.label}: the next play did not get the audio the server then sent (opened=${second.opened}, ${second.bytes} bytes)"
            }
        }
        assertNoProblems("the streaming cache", problems)
    }

    // --- in-app downloads ---

    @Test
    fun inAppDownload_doesNotCompleteOnAnErrorAnswerSentAsAudio() {
        // The Media3 download manager of DownloadUtil, with its real download cache and data source
        // (the one the player uses), as DownloaderManager hands requests to it.
        val manager = DownloadUtil.getDownloadManager(context)
        // Media3's default needs a validated network, which the Robolectric connectivity shadow has not.
        manager.setRequirements(Requirements(0))
        manager.setMinRetryCount(0) // a refused answer is then a failed download at once, not after the retry delays
        manager.resumeDownloads()
        val problems = mutableListOf<String>()
        val cache = downloadCache()

        // A control first: real audio must download, so that a pass of this test is not a broken harness.
        serve("dl-control", audioAnswer())
        val control = downloadAndWait(manager, "dl-control", downloadUri("dl-control"))
        val controlKeys = cache.keys.toSet()
        assertTrue(
            "Harness check: real audio must download (state ${control.state}, ${control.bytesDownloaded} bytes, ${controlKeys.size} cache entries)",
            control.state == Download.STATE_COMPLETED && control.bytesDownloaded == AUDIO.size.toLong() && controlKeys.size == 1,
        )

        for ((index, variant) in variants("audio/mpeg").withIndex()) {
            val id = "dl-$index"
            serve(id, answer(variant))
            val download = downloadAndWait(manager, id, downloadUri(id))
            if (download.state == Download.STATE_COMPLETED) {
                problems += "${variant.label}: the download finished as completed (${download.bytesDownloaded} bytes)"
            }
        }
        val stored = cache.keys - controlKeys
        if (stored.isNotEmpty()) {
            problems += "the download cache holds ${stored.size} more entries than the audio, all of them error answers (${stored.sumOf { cachedBytes(cache, it) }} bytes)"
        }
        assertNoProblems("in-app downloads", problems)
    }

    // --- folder downloads ---

    @Test
    fun folderDownload_doesNotSaveAnErrorAnswerSentAsAudio() {
        // ExternalAudioWriter.transfer into a document tree (the download folder the user picks),
        // here a folder of the test machine served by FolderDocumentsProvider.
        val folder = temporaryFolder.newFolder("download-folder")
        FolderDocumentsProvider.folder = folder
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID).toString(),
        )

        // A control first: real audio must be saved, or a pass of this test would prove nothing.
        serve("folder-control", audioAnswer())
        val controlOutcome = transfer("folder-control", "Control song")
        val controlFiles = folder.listFiles { file -> file.name.contains("Control song") }.orEmpty()
        assertTrue(
            "Harness check: real audio must be saved to the folder (outcome $controlOutcome, ${controlFiles.size} file(s))",
            controlOutcome == FolderTransferOutcome.SAVED && controlFiles.size == 1 && controlFiles[0].readBytes().contentEquals(AUDIO),
        )

        val problems = mutableListOf<String>()
        for ((index, variant) in variants("audio/mpeg").withIndex()) {
            val id = "folder-$index"
            serve(id, answer(variant))
            val outcome = transfer(id, "Song $index")
            val saved = folder.listFiles { file -> file.name.contains("Song $index") }.orEmpty()
            if (saved.isNotEmpty() || outcome == FolderTransferOutcome.SAVED) {
                problems += "${variant.label}: the transfer ended $outcome and left ${saved.size} file(s) in the download folder (${saved.sumOf { it.length() }} bytes)"
            }
            if (outcome == FolderTransferOutcome.SAVED) {
                // The row is written on a worker thread.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (DownloadRepository().getDownload(id) == null && System.nanoTime() < deadline) Thread.sleep(25)
                if (DownloadRepository().getDownload(id) != null) problems += "${variant.label}: the song was recorded as a downloaded song"
            }
        }
        assertNoProblems("folder downloads", problems)
    }

    private fun transfer(id: String, title: String): FolderTransferOutcome {
        val song = Child(id).apply {
            this.title = title
            artist = "Artist"
            album = "Album"
        }
        return onBackgroundThread { ExternalAudioWriter.transfer(context, "server-1", { "server-1" }, song, null, null) { false } }
    }

    // --- the Glide cache ---

    @Test
    fun glideCache_doesNotKeepAnErrorAnswerSentAsAnImage() {
        // The cover request of the screens: CustomGlideRequest's URL, with its disk cache
        // strategy and signature, through Glide with the real IPv6StringLoader. Loaded as a file:
        // that is the loader's verdict on the answer without a decoder in between (a decoder would
        // refuse the text, but only after the loader has stored it, and Robolectric's graphics are
        // not a reliable judge of what is an image). The disk cache is shared by the file and the
        // bitmap request: the same data key (source key and signature).
        // DATA instead of the screens' ALL: a file has no resource encoder, the data key is the same.
        fun optionsFor(id: String) = RequestOptions().diskCacheStrategy(DiskCacheStrategy.DATA).signature(ObjectKey(id))

        // A control first: a real image must load, so that a pass of this test is not a broken harness.
        serve("cover-control", imageAnswer())
        val control = loadFile(coverUrl("cover-control"), optionsFor("cover-control"))
        assertTrue("Harness check: a real image must load through Glide", control != null && control.readBytes().contentEquals(IMAGE))

        val problems = mutableListOf<String>()
        for ((index, variant) in variants("image/jpeg").withIndex()) {
            val id = "cover-$index"
            val options = optionsFor(id)
            serve(id, answer(variant))
            val filesBefore = glideDiskCacheFiles().toSet()
            val first = loadFile(coverUrl(id), options)
            if (first != null) problems += "${variant.label}: Glide took the error answer as the cover (${first.length()} bytes)"

            val stored = (glideDiskCacheFiles().toSet() - filesBefore).filter { holdsAnError(it) }
            if (stored.isNotEmpty()) problems += "${variant.label}: Glide's disk cache stored the error answer under the cover's key (${stored.sumOf { it.length() }} bytes)"

            // The next load of the same cover, when the server has it, must ask the server.
            serve(id, imageAnswer())
            val before = requestsFor(id)
            val second = loadFile(coverUrl(id), options)
            if (requestsFor(id) == before) {
                problems += "${variant.label}: the next load of the cover was answered from Glide's cache without asking the server"
            } else if (second == null || !second.readBytes().contentEquals(IMAGE)) {
                problems += "${variant.label}: the next load did not get the image the server then sent"
            }
        }
        assertNoProblems("the Glide cache", problems)
    }

    // --- the cover content provider ---

    @Test
    fun coverProvider_refusesAnErrorAnswerSentAsAnImage() {
        // content://<authority>/albumArt/<id>, what the system UI and the car open.
        // A control first: a real image must come through, so that a pass of this test is not a broken harness.
        serve("provider-control", imageAnswer())
        assertTrue("Harness check: a real image must come through the provider", openFromProvider("provider-control")?.contentEquals(IMAGE) == true)

        val problems = mutableListOf<String>()
        for ((index, variant) in variants("image/jpeg").withIndex()) {
            val id = "provider-$index"
            serve(id, answer(variant))
            val first = openFromProvider(id)
            if (first != null) problems += "${variant.label}: the provider handed the error answer over as an image file (${first.size} bytes)"

            // The next open of the same cover, when the server has it, must ask the server.
            serve(id, imageAnswer())
            val before = requestsFor(id)
            val second = openFromProvider(id)
            if (requestsFor(id) == before) {
                problems += "${variant.label}: the next open was answered from Glide's cache without asking the server"
            } else if (second == null || !second.contentEquals(IMAGE)) {
                problems += "${variant.label}: the next open did not get the image the server then sent"
            }
        }
        assertNoProblems("the cover content provider", problems)
    }

    /**
     * The bytes the provider hands to a caller for the cover, or null when it refuses (a
     * FileNotFoundException, which is what a caller of the provider gets for a cover that is not
     * there). Called off the main thread, as a provider is by its callers: it waits for Glide.
     */
    private fun openFromProvider(id: String): ByteArray? = onBackgroundThread {
        try {
            context.contentResolver.openFileDescriptor(AlbumArtContentProvider.contentUri(id), "r")?.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
            }
        } catch (e: FileNotFoundException) {
            null
        }
    }

    /** The file Glide gives for [url] with [options], or null when the load fails. Off the main thread, as Glide's futures need. */
    private fun loadFile(url: String, options: RequestOptions): File? = onBackgroundThread {
        try {
            Glide.with(context).asFile().load(url).apply(options).submit().get(20, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            null
        }
    }

    private fun <T> onBackgroundThread(work: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(Callable { work() }).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    // --- helpers: the data sources ---

    private class Observed(val opened: Boolean, val bytes: Int, val failure: String?)

    /** Opens the source for the whole file and reads it to the end, as the player's loader does. */
    private fun readAll(factory: DataSource.Factory, uri: Uri): Observed {
        val source = factory.createDataSource()
        val spec = DataSpec.Builder().setUri(uri).setFlags(DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN).build()
        return try {
            source.open(spec)
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                total += read
            }
            Observed(true, total, null)
        } catch (e: IOException) {
            Observed(false, 0, e.javaClass.simpleName)
        } finally {
            source.close()
        }
    }

    private fun cachedBytes(cache: Cache, key: String): Long = cache.getCachedSpans(key).sumOf { it.length }

    private fun streamUri(id: String): Uri = MusicUtil.getStreamUri(id)

    private fun downloadUri(id: String): Uri = MusicUtil.getDownloadUri(id, null)

    private fun coverUrl(id: String): String = CustomGlideRequest.createUrl(id, Preferences.getPlayerImageSize())

    // --- helpers: the caches ---

    /** The entries of Glide's disk cache (`InternalCacheDiskCacheFactory(context, "cache", ...)` in `CustomGlideModule`). */
    private fun glideDiskCacheFiles(): List<File> =
        File(context.cacheDir, "cache").listFiles { file -> file.isFile && !file.name.startsWith("journal") }?.toList().orEmpty()

    private fun holdsAnError(file: File): Boolean = String(file.readBytes(), Charsets.ISO_8859_1).contains("subsonic-response")

    private fun downloadUtilField(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun downloadCache(): Cache {
        DownloadUtil.getDownloadManager(context) // creates the download cache
        return downloadUtilField("downloadCache").get(null) as Cache
    }

    /**
     * DownloadUtil keeps its caches in statics, and Robolectric gives every test a new app folder:
     * release what an earlier test built, so each test starts with an empty cache of its own.
     */
    private fun resetDownloadUtil() {
        (downloadUtilField("downloadManager").get(null) as DownloadManager?)?.let { runCatching { it.release() } }
        (downloadUtilField("streamingCache").get(null) as SimpleCache?)?.let { runCatching { it.release() } }
        (downloadUtilField("downloadCache").get(null) as Cache?)?.let { runCatching { it.release() } }
        (downloadUtilField("databaseProvider").get(null) as StandaloneDatabaseProvider?)?.let { runCatching { it.close() } }
        for (name in listOf(
            "dataSourceFactory", "httpDataSourceFactory", "databaseProvider", "streamingCacheDirectory", "downloadDirectory",
            "downloadCache", "streamingCache", "downloadManager", "downloaderManager", "downloadNotificationHelper",
        )) {
            downloadUtilField(name).set(null, null)
        }
    }

    /** Adds the download and waits (pumping the main looper the manager reports on) until it ends. */
    private fun downloadAndWait(manager: DownloadManager, id: String, uri: Uri): Download {
        manager.addDownload(DownloadRequest.Builder(id, uri).build())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        var last: Download? = null
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val download = manager.downloadIndex.getDownload(id)
            last = download
            if (download != null && (download.state == Download.STATE_COMPLETED || download.state == Download.STATE_FAILED)) {
                return download
            }
            Thread.sleep(25)
        }
        throw AssertionError("The download of $id did not end in 20 seconds (state ${last?.state}, stop reason ${last?.stopReason}, not met ${manager.notMetRequirements})")
    }

    // --- helpers: the answers ---

    private class Variant(val label: String, val contentType: String, val body: String)

    /** The three answers every sink is fed: XML and JSON errors under [mediaType], and the specification's `text/xml`. */
    private fun variants(mediaType: String) = listOf(
        Variant("XML error as $mediaType", mediaType, ERROR_XML),
        Variant("JSON error as $mediaType", mediaType, ERROR_JSON),
        Variant("XML error as text/xml", "text/xml;charset=UTF-8", ERROR_XML),
    )

    private fun serve(id: String, response: MockResponse) {
        answers.computeIfAbsent(id) { ConcurrentLinkedQueue() }.add(response)
    }

    private fun requestsFor(id: String): Int = served[id]?.get() ?: 0

    private fun answer(variant: Variant): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", variant.contentType).body(variant.body).build()

    private fun audioAnswer(): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(AUDIO)).build()

    private fun imageAnswer(): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(IMAGE)).build()

    private fun assertNoProblems(sink: String, problems: List<String>) {
        assertTrue("$sink keeps or shows a Subsonic error answer sent with HTTP 200:\n" + problems.joinToString("\n") { "  - $it" }, problems.isEmpty())
    }

    private companion object {
        /** Spec-shaped (`Responses/error.md`), code 70 "data not found". */
        const val ERROR_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"70\" message=\"The requested data was not found.\"/></subsonic-response>"

        const val ERROR_JSON = "{\"subsonic-response\":{\"status\":\"failed\",\"version\":\"1.16.1\"," +
            "\"error\":{\"code\":70,\"message\":\"The requested data was not found.\"}}}"

        /** Not decodable audio, and not text: the data sources and caches do not look inside. */
        val AUDIO = ByteArray(4096) { (it * 31 + 7).toByte() }

        /** The start of a PNG, then filler: never decoded, only compared. */
        val IMAGE = ByteArray(2048) { if (it < 8) byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)[it] else (it * 17 + 3).toByte() }
    }
}

/**
 * A document tree over [folder], a folder of the test machine: what `DocumentFile.fromTreeUri`
 * reads and writes when the user has picked a download folder. Flat: the root and the files in it,
 * with the document ids `root` and `root/<file name>`.
 *
 * A plain `ContentProvider`, not a `DocumentsProvider`: Robolectric's content resolver calls the
 * five-argument `query`, which `DocumentsProvider` refuses (the platform calls the other one).
 */
class FolderDocumentsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(projection ?: COLUMNS)
        val documentId = DocumentsContract.getDocumentId(uri)
        if (uri.pathSegments.last() == "children") {
            file(documentId).listFiles().orEmpty().forEach { addRow(cursor, "$ROOT_ID/${it.name}", projection ?: COLUMNS) }
        } else {
            addRow(cursor, documentId, projection ?: COLUMNS)
        }
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val parentUri = extras?.getParcelable<Uri>(EXTRA_URI) ?: return null
        return when (method) {
            "android:createDocument" -> {
                val name = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)!!
                File(file(DocumentsContract.getDocumentId(parentUri)), name).createNewFile()
                Bundle().apply { putParcelable(EXTRA_URI, DocumentsContract.buildDocumentUriUsingTree(parentUri, "$ROOT_ID/$name")) }
            }
            "android:deleteDocument" -> {
                file(DocumentsContract.getDocumentId(parentUri)).delete()
                Bundle()
            }
            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun file(documentId: String): File = if (documentId == ROOT_ID) folder else File(folder, documentId.removePrefix("$ROOT_ID/"))

    private fun addRow(cursor: MatrixCursor, documentId: String, columns: Array<out String>) {
        val file = file(documentId)
        val isDirectory = documentId == ROOT_ID
        val values = mapOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID to documentId,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME to (if (isDirectory) "download-folder" else file.name),
            DocumentsContract.Document.COLUMN_MIME_TYPE to
                (if (isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"),
            DocumentsContract.Document.COLUMN_FLAGS to
                (if (isDirectory) DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                else DocumentsContract.Document.FLAG_SUPPORTS_WRITE or DocumentsContract.Document.FLAG_SUPPORTS_DELETE),
            DocumentsContract.Document.COLUMN_SIZE to file.length(),
            DocumentsContract.Document.COLUMN_LAST_MODIFIED to file.lastModified(),
        )
        cursor.addRow(columns.map { values[it] })
    }

    companion object {
        const val AUTHORITY = "com.gesaracino.cithara.test.folder"
        const val ROOT_ID = "root"

        /** `DocumentsContract.EXTRA_URI`, which the SDK hides. */
        private const val EXTRA_URI = "uri"

        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        lateinit var folder: File
    }
}
