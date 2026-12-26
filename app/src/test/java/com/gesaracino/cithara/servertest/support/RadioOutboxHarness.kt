@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.support

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.runOutboxInProcess
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.radio.RadioStationValue
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.repository.RadioRepositoryHarnessFactory
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.LegacyOpenSubsonicFlags
import com.gesaracino.cithara.subsonic.profile.NetworkProfileFetcher
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileRefresher
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * The production delivery path of a radio write, assembled over a case's own database and aimed at the route of a
 * live server (the durable radio outbox). It builds, per case, the objects
 * `LibraryGraph` builds, with the production classes and constructors:
 *
 * ```
 * RadioRepository (its test constructor)
 *   -> DurableSubmitter (what RadioOutboxBridge.submit does: save through RadioOutbox, report, ask for delivery)
 *   -> RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))   // a PENDING row
 *   ... deliver() = runOutboxInProcess(activeServer, isOffline, OutboxProcessor(...))       // the app's in-process trigger
 *   -> RadioOutbox.send -> RadioSnapshotReader + OutboxWriteClient -> LiveRoute -> the live server
 * ```
 *
 * over an in-memory database that is the app's `AppDatabase` instance for the life of the harness (the repository's
 * saved stations and overlay read `AppDatabase.getInstance()`), a `server` row made by [LiveRoute.server], one
 * [ServerChangeCounter], and the server profile recorded by the production [ServerProfileRefresher] (so
 * `ServerPolicies`, such as Ampache's home-page rule, act as in the app) into the app's [ServerProfileStore], the one
 * the outbox's own capability read. No preference is written; no production class is changed.
 *
 * **Delivery is released by the case.** The submitter records that delivery was requested ([deliveryRequests]) and
 * does nothing else; the case calls [deliver] (or [deliverAndAwait]) when it wants the processor to run, so it can see
 * the state between the save and the dispatch. [isOffline] is the offline supplier of the trigger.
 *
 * **Lifecycle stages** ([Stage]): a station write is checked at SAVED ([createStation] and its siblings), then
 * DISPATCHED ([assertDispatched]), ANSWERED ([awaitAnswered]), SERVER_STATE (the case's own raw-client read, wrapped in
 * [atStage]), RECONCILED ([assertReconciled]) and TERMINAL ([assertTerminal]). A failed check or a timed-out wait names
 * the stage that was not reached, the last stage completed, the row's state and attempts and the number of write
 * requests: never a URL, a query, a credential or a server message.
 *
 * Waits are bounded polls of an observable condition with the main looper idled (Retrofit and the repository deliver on
 * it); `Thread.sleep` is only the poll interval.
 *
 * Not covered here: `RadioOutboxBridge`'s ordering and active-server gate as wired in `LibraryGraph`, and the
 * WorkManager trigger. The submitter keeps the bridge's per-server order.
 *
 * Create it inside a case (the route must be running), close it in `finally` or with `use`.
 */
class RadioOutboxHarness private constructor(
    private val live: LiveRoute,
    val account: ServerUnderTest.Account,
    val serverId: String,
    val db: AppDatabase,
    private val previousInstance: Any?,
    private val isOfflineSupplier: () -> Boolean,
    val clock: HarnessClock,
) : AutoCloseable {

    /** The lifecycle of one station write, in order. */
    enum class Stage(val label: String) {
        SAVED("saved"),
        DISPATCHED("dispatched"),
        ANSWERED("answered"),
        SERVER_STATE("server state"),
        RECONCILED("reconciled"),
        TERMINAL("terminal"),
    }

    /** A time source for the processor: real time plus what [advance] adds (backoff without waiting for it). */
    class HarnessClock {
        @Volatile
        private var offsetMillis = 0L
        fun now(): Long = System.currentTimeMillis() + offsetMillis
        fun advance(millis: Long) {
            offsetMillis += millis
        }
    }

    /** One `radio-write` row as the case sees it (never its payload). */
    data class RadioRow(val operationId: String, val state: String, val attempts: Int, val revision: String, val action: String, val key: String) {
        override fun toString(): String = "RadioRow($action key=$key state=$state attempts=$attempts)"
    }

    /** What a case expects a station to be: [homepage] as the server reads it back (blank means none). */
    data class Station(val name: String, val stream: String, val homepage: String?)

    /** One station write the case made through the repository, followed through the stages. */
    class StationWrite internal constructor(
        val action: String,
        val operation: String,
        /** For a create, the temporary key of its row; for an update or a delete, the station's id. */
        val key: String,
        internal val writesBefore: Int,
    ) {
        /** For a create, the station's id on the server once [assertReconciled] has read the mapping; else the id given. */
        var stationId: String? = if (action == "create") null else key
            internal set
        override fun toString(): String = "StationWrite($action)"
    }

    private class Seen(val request: RecordedRequest, val operation: String)

    /**
     * The server the app would call active: what the repository, the delivery trigger and the submitter's gate read
     * (the isolation case of INTEG-027). Defaults to the case's own server; a case switches it with [activeServerId].
     */
    @Volatile
    var activeServerId: String = serverId

    private var changes = ServerChangeCounter()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())

    /** The signal-in requests `OutboxProcessor` raised (`onAuthenticationRequired`): server ids only. */
    val authenticationSignals: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    private var factory = LibraryRemoteDataSourceFactory(db.serverDao())
    private var radioOutbox = RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
    private var store = OutboxStore(db, changes)

    /** The production processor with the radio handler only (the app's has more handlers, none concerns radio). */
    var processor = newProcessor()
        private set

    private fun newProcessor() = OutboxProcessor(
        db.outboxDao(), store, changes, listOf(radioOutbox),
        clock = clock::now,
        onAuthenticationRequired = { authenticationSignals += it },
    )

    /** The production outbox of the case; INTEG-027 uses `resolveCandidate`, `discard` and the overlay through it. */
    val outbox: RadioOutbox get() = radioOutbox
    val changeCounter: ServerChangeCounter get() = changes
    private val profiles = ServerProfileStore()
    private val capabilities = OperationCapabilities(profiles, { activeServerId }, managed = RadioCapabilities.OPERATIONS)

    private val deliveryRequestCounter = AtomicInteger()

    /** How many times the submitter asked for delivery (a saved change asks once), as `requestOutboxWork` is asked in the app. */
    val deliveryRequests: Int get() = deliveryRequestCounter.get()

    /**
     * TEST-ONLY, used by the harness's self-test and never by a suite: run right after the repository answered a save
     * and before the stage SAVED checks, so a self-test can make a request reach the stand-in server at that moment
     * and show that the SAVED check sees it. Null (off) by default.
     */
    @Volatile
    internal var afterRepositoryAnswered: (() -> Unit)? = null

    private val tails = HashMap<String, Job>()
    private val seen = ArrayList<Seen>()
    private var deliveryJob: Job? = null
    private val deliveryFailure = AtomicReference<String?>()
    /** The last stage completed by the write in progress; reset when a new write starts, so a failure names only its own write's stages. */
    private var lastStage: Stage? = null
    private var refresherJob: Job? = null
    private val knownCreateKeys = HashSet<String>()
    private val addedServers = ArrayList<String>()

    /** The production repository over the case's database and server (what a screen's view model holds). */
    var repository: RadioRepository = newRepository()
        private set

    private fun newRepository(): RadioRepository = RadioRepositoryHarnessFactory.create(
        capabilities, profiles, { activeServerId }, changes,
        { server, stations -> replaceCache(server, stations) },
        { server, epoch, action, id, name, stream, homepage, done -> submit(server, epoch, action, id, name, stream, homepage, done) },
    )

    // ---- what RadioRepository.replaceCache and RadioOutboxBridge.submit do ---------------------------------------

    /** `RadioRepository.replaceCache` (private there), on the case's database. */
    private fun replaceCache(server: String, stations: List<InternetRadioStationCache>) {
        db.runInTransaction {
            db.internetRadioStationDao().deleteSubsonic(server)
            db.internetRadioStationDao().deleteSubsonic("")
            db.internetRadioStationDao().insertAllFor(server, stations)
        }
    }

    /** `RadioOutboxBridge.submit`: saved in capture order per server, reported on the main looper, delivery requested. */
    @Synchronized
    private fun submit(server: String, epoch: Long, action: String, id: String?, name: String?, stream: String?, homepage: String?, done: Consumer<Boolean>) {
        val previous = tails[server]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            val result = try {
                when (action) {
                    "create" -> radioOutbox.create(server, epoch, name.orEmpty(), stream.orEmpty(), homepage) != null
                    "update" -> id != null && radioOutbox.edit(server, epoch, id, name.orEmpty(), stream.orEmpty(), homepage)
                    "delete" -> id != null && radioOutbox.delete(server, epoch, id)
                    else -> false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            main.post {
                changes.deliverIfCurrent(server, epoch) {
                    if (server == activeServerId) done.accept(result)
                }
                if (result) deliveryRequestCounter.incrementAndGet()
            }
        }
        tails[server] = job
        job.invokeOnCompletion { synchronized(this) { if (tails[server] === job) tails.remove(server) } }
        job.start()
    }

    // ---- delivery -------------------------------------------------------------------------------------------------

    /** Whether the trigger's offline gate says offline: a case sets it to see that nothing is sent. */
    @Volatile
    var offline: Boolean = false

    /**
     * The in-process trigger the app uses after a save and on reconnect (`runOutboxInProcess`), started now in the
     * harness's scope; returns the running pass. Waiting for it is [awaitDelivery].
     */
    fun deliver(): Job {
        deliveryFailure.set(null)
        val job = scope.launch {
            try {
                runOutboxInProcess({ activeServerId }, { offline || isOfflineSupplier() }, processor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                deliveryFailure.set(e.javaClass.simpleName)
            }
        }
        deliveryJob = job
        return job
    }

    /** [deliver], then wait (bounded) until the pass has ended. A failure of the pass is reported by its class only. */
    fun deliverAndAwait(seconds: Long = DELIVERY_SECONDS) {
        deliver()
        awaitDelivery(seconds)
    }

    /** Waits for the pass started by the last [deliver]; the main looper runs meanwhile. */
    fun awaitDelivery(seconds: Long = DELIVERY_SECONDS) {
        val job = deliveryJob ?: throw AssertionError(diagnostic(Stage.ANSWERED, null, "no delivery pass was started: call deliver() first"))
        await(Stage.ANSWERED, null, "the delivery pass to end", seconds) { job.isCompleted }
        deliveryFailure.get()?.let { throw AssertionError(diagnostic(Stage.ANSWERED, null, "the delivery pass failed with $it")) }
    }

    /** Waits (bounded) for a pass started by [deliver] that is not the last one ([awaitDelivery] waits for the last); the main looper runs meanwhile. */
    fun awaitPass(job: Job, seconds: Long = DELIVERY_SECONDS) {
        await(Stage.ANSWERED, null, "a delivery pass to end", seconds) { job.isCompleted }
        deliveryFailure.get()?.let { throw AssertionError(diagnostic(Stage.ANSWERED, null, "a delivery pass failed with $it")) }
    }

    /**
     * Stage DISPATCHED, for a route that holds the answers of [write]'s operation ([LiveRoute.holdAnswers]): waits
     * (bounded) until the request reached the route and its answer is being held, so the pass that sent it is running.
     */
    fun awaitHeldAnswer(write: StationWrite, seconds: Long = DEFAULT_SECONDS) {
        await(Stage.DISPATCHED, write, "the answer of the ${write.operation} request to be held by the route", seconds) { live.heldAnswers >= 1 }
        drain()
    }

    // ---- the case's writes (stage SAVED) -------------------------------------------------------------------------

    /** `RadioRepository.createInternetRadioStation`; checks stage SAVED. */
    fun createStation(name: String, stream: String, homepage: String?): StationWrite =
        write("create", "createInternetRadioStation", null) { listener -> repository.createInternetRadioStation(name, stream, homepage, listener) }

    /** `RadioRepository.updateInternetRadioStation`; checks stage SAVED. */
    fun updateStation(id: String, name: String, stream: String, homepage: String?): StationWrite =
        write("update", "updateInternetRadioStation", id) { listener -> repository.updateInternetRadioStation(id, name, stream, homepage, listener) }

    /** `RadioRepository.deleteInternetRadioStation`; checks stage SAVED. */
    fun deleteStation(id: String): StationWrite =
        write("delete", "deleteInternetRadioStation", id) { listener -> repository.deleteInternetRadioStation(id, listener) }

    /** What [tryCreateStation] saw: the repository's answer and, when it saved the change, the write (stage SAVED checked). */
    class Attempt internal constructor(val kind: RadioRepository.WriteResult.Kind, val write: StationWrite?)

    /**
     * A create whose first answer the case does not dictate (the repository answers `NOT_SUPPORTED` at once, with
     * nothing saved and no request, only where the server's documented API version or documentation says it lacks the
     * operation; a server whose radio list merely fails, LMS for example, is `PENDING`). `PENDING` is followed through
     * stage SAVED; any other kind is returned for the case to judge, after checking that nothing was saved or sent.
     */
    fun tryCreateStation(name: String, stream: String, homepage: String?): Attempt {
        lastStage = null
        drain()
        val rowsBefore = radioRows().size
        val writesBefore = writesSeen("createInternetRadioStation")
        val requestsBefore = deliveryRequests
        val result = AtomicReference<RadioRepository.WriteResult>()
        repository.createInternetRadioStation(name, stream, homepage, RadioRepository.WriteListener { result.set(it) })
        await(Stage.SAVED, null, "the repository to report the result of the create") { result.get() != null }
        val kind = result.get().kind
        if (kind == RadioRepository.WriteResult.Kind.PENDING) {
            return Attempt(kind, write("create", "createInternetRadioStation", null, saved = result, writesBeforeSave = writesBefore, requestsBeforeSave = requestsBefore))
        }
        if (radioRows().size != rowsBefore) throw AssertionError(diagnostic(Stage.SAVED, null, "a create reported $kind left a row behind"))
        drain()
        if (writesSeen("createInternetRadioStation") != writesBefore) throw AssertionError(diagnostic(Stage.SAVED, null, "a create reported $kind sent a request"))
        return Attempt(kind, null)
    }

    private fun write(
        action: String, operation: String, id: String?,
        saved: AtomicReference<RadioRepository.WriteResult>? = null,
        writesBeforeSave: Int? = null,
        requestsBeforeSave: Int? = null,
        call: (RadioRepository.WriteListener) -> Unit = {},
    ): StationWrite {
        lastStage = null
        drain()
        val writesBefore = writesBeforeSave ?: writesSeen(operation)
        val requestsBefore = requestsBeforeSave ?: deliveryRequests
        val result = saved ?: AtomicReference<RadioRepository.WriteResult>()
        if (saved == null) {
            call(RadioRepository.WriteListener { result.set(it) })
            await(Stage.SAVED, null, "the repository to report the result of the $action") { result.get() != null }
        }
        afterRepositoryAnswered?.invoke()
        val kind = result.get().kind
        if (kind != RadioRepository.WriteResult.Kind.PENDING) {
            throw AssertionError(diagnostic(Stage.SAVED, null, "the $action was reported $kind instead of PENDING"))
        }
        val row = newRow(action, id)
        val write = StationWrite(action, operation, row.key, writesBefore)
        if (action == "create") knownCreateKeys += row.key
        if (row.state != OutboxProcessor.PENDING || row.attempts != 0) {
            throw AssertionError(diagnostic(Stage.SAVED, write, "the saved $action is not a fresh pending row"))
        }
        // The route's requests are counted only once drained: without this a request that arrived after the save is not seen.
        drain()
        val writes = writesSeen(operation) - writesBefore
        if (writes != 0) throw AssertionError(diagnostic(Stage.SAVED, write, "a $operation request was sent before delivery ran"))
        await(Stage.SAVED, write, "the submitter to ask for delivery") { deliveryRequests > requestsBefore }
        complete(Stage.SAVED)
        return write
    }

    /** The one new row of the write just made: a create's key is new; an update's or delete's is the station id. */
    private fun newRow(action: String, id: String?): RadioRow {
        val rows = radioRows().filter { it.action == action && (if (action == "create") it.key !in knownCreateKeys else it.key == id) }
        if (rows.size != 1) {
            throw AssertionError(diagnostic(Stage.SAVED, null, "expected one saved $action row but found ${rows.size}"))
        }
        return rows.single()
    }

    // ---- coalesced writes (INTEG-027): a save that replaces or removes the pending row instead of adding one --------------

    /**
     * The editor edits a station that has not been delivered yet by its temporary key: `RadioOutbox.enqueue` folds the
     * new values into the pending create (the same row, a new revision, still `pending` with no attempt) and no second
     * row is made. Checks stage SAVED for that save: the repository reports `PENDING`, the one row of [write] is still a
     * create, fresh, with a new revision, nothing was sent, delivery was asked for. Returns the row.
     */
    fun updatePendingStation(write: StationWrite, name: String, stream: String, homepage: String?): RadioRow {
        val before = coalescible(write, "update")
        val row = coalesced(write, before, "update") { listener -> repository.updateInternetRadioStation(write.key, name, stream, homepage, listener) }
        if (row == null) throw AssertionError(diagnostic(Stage.SAVED, write, "the update of the pending station removed its row"))
        if (row.action != "create") throw AssertionError(diagnostic(Stage.SAVED, write, "the update of a pending create made a ${row.action} row instead of folding into the create"))
        return row
    }

    /**
     * Deleting a station that has not been delivered yet drops its create (`RadioOutbox.enqueue` acknowledges the pending
     * row): the repository reports `PENDING`, no row of the write is left and nothing was sent. Checks stage SAVED.
     */
    fun deletePendingStation(write: StationWrite) {
        val before = coalescible(write, "delete")
        val row = coalesced(write, before, "delete") { listener -> repository.deleteInternetRadioStation(write.key, listener) }
        if (row != null) throw AssertionError(diagnostic(Stage.SAVED, write, "the delete of a pending create left a ${row.action} row (${row.state})"))
    }

    private fun coalescible(write: StationWrite, action: String): RadioRow {
        drain()
        val row = rowOf(write) ?: throw AssertionError(diagnostic(Stage.SAVED, write, "the $action of a pending station needs its row, which is gone"))
        if (row.state != OutboxProcessor.PENDING) throw AssertionError(diagnostic(Stage.SAVED, write, "the row is ${row.state}, not pending: nothing to fold the $action into"))
        return row
    }

    private fun coalesced(write: StationWrite, before: RadioRow, action: String, call: (RadioRepository.WriteListener) -> Unit): RadioRow? {
        lastStage = null
        val rowsBefore = radioRows().size
        val sentBefore = WRITES.sumOf { writesSeen(it) }
        val requestsBefore = deliveryRequests
        val result = AtomicReference<RadioRepository.WriteResult>()
        call(RadioRepository.WriteListener { result.set(it) })
        await(Stage.SAVED, write, "the repository to report the result of the $action of the pending station") { result.get() != null }
        val kind = result.get().kind
        if (kind != RadioRepository.WriteResult.Kind.PENDING) throw AssertionError(diagnostic(Stage.SAVED, write, "the $action was reported $kind instead of PENDING"))
        await(Stage.SAVED, write, "the submitter to ask for delivery") { deliveryRequests > requestsBefore }
        drain()
        if (WRITES.sumOf { writesSeen(it) } != sentBefore) throw AssertionError(diagnostic(Stage.SAVED, write, "a write request was sent before delivery ran"))
        val after = rowOf(write)
        val expectedRows = if (action == "delete") rowsBefore - 1 else rowsBefore
        if (radioRows().size != expectedRows) throw AssertionError(diagnostic(Stage.SAVED, write, "the $action of the pending station changed the number of rows from $rowsBefore to ${radioRows().size}"))
        if (after != null) {
            if (after.revision == before.revision) throw AssertionError(diagnostic(Stage.SAVED, write, "the $action did not give the row a new revision"))
            if (after.state != OutboxProcessor.PENDING || after.attempts != 0) throw AssertionError(diagnostic(Stage.SAVED, write, "the folded row is not a fresh pending row"))
        }
        complete(Stage.SAVED)
        return after
    }

    /**
     * Stage ANSWERED for a write whose request count is not the case's to assert here (two creates share one operation):
     * the pass has ended and the row of [write] is gone (acknowledged). Counts nothing.
     */
    fun assertAcknowledged(write: StationWrite, seconds: Long = DELIVERY_SECONDS) {
        awaitDelivery(seconds)
        drain()
        if (rowOf(write) != null) throw AssertionError(diagnostic(Stage.ANSWERED, write, "the write was not confirmed: the row was left in a state other than acknowledged"))
        complete(Stage.ANSWERED)
    }

    // ---- what a restart, a purge, a discard, a sign-in and "Use this match" do (INTEG-027) ----------------------------------

    /**
     * A new process over the same database: new [RadioOutbox], [OutboxStore], [OutboxProcessor] and [ServerChangeCounter]
     * (and a repository over them), as the app builds them at its start. Nothing in memory survives (a create's
     * confirmed station, a station's epoch, the object of the HTTP cache); the database, the route, the profile and the
     * files of the HTTP cache do. Call it between passes, never while one runs.
     */
    fun restart() {
        deliveryJob?.let { job -> await(Stage.ANSWERED, null, "the running pass to end before the restart") { job.isCompleted } }
        HttpCacheOwner.endProcess()
        factory = LibraryRemoteDataSourceFactory(db.serverDao()) // It keeps the clients, which hold the ended cache.
        changes = ServerChangeCounter()
        radioOutbox = RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
        store = OutboxStore(db, changes)
        processor = newProcessor()
        repository = newRepository()
        synchronized(this) { tails.clear() }
    }

    /**
     * Leaves the row of [write] as a process that died AFTER it started the dispatch would have left it: the payload as
     * the handler's pre-dispatch step writes it (`dispatched` true, `beforeIds` the station ids of a fresh list read,
     * `sent` the desired values), then `sending` (`OutboxProcessor.run` writes `sending` just before it calls the
     * handler). It SIMULATES that death: the create is not sent. The next pass, by a new processor, must turn it into
     * `uncertain` and never replay it.
     */
    fun leaveSendingLikeADeadProcess(write: StationWrite) {
        val row = pendingRowOf(write)
        val fresh = runBlocking(Dispatchers.IO) { RadioSnapshotReader(factory).read(serverId) } as? RadioRead.Fresh
            ?: throw AssertionError(diagnostic(Stage.SAVED, write, "the station list could not be read to record beforeIds"))
        val gson = com.google.gson.Gson()
        val payload = JsonParser.parseString(row.payload).asJsonObject
        payload.add("beforeIds", gson.toJsonTree(fresh.stations.map { it.id }))
        payload.add("sent", gson.toJsonTree(RadioStationValue("", payload.get("name").asString, payload.get("stream").asString,
            payload.get("homepage")?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() })))
        payload.addProperty("dispatched", true)
        writeSending(row, gson.toJson(payload))
    }

    /**
     * Leaves the row of [write] as a process that died AFTER the claim and BEFORE the pre-dispatch write would have left
     * it: `sending` with the payload untouched (marker `dispatched` false). Nothing was sent; the next pass sends it once.
     */
    fun leaveClaimedButNeverDispatched(write: StationWrite) {
        val row = pendingRowOf(write)
        if (JsonParser.parseString(row.payload).asJsonObject.get("dispatched")?.asBoolean != false)
            throw AssertionError(diagnostic(Stage.SAVED, write, "a new create is not saved with dispatched=false"))
        writeSending(row, row.payload)
    }

    /**
     * Leaves the row of [write] as a row saved by a previous app version: the payload has no `dispatched` field, state
     * `sending`. Absence of the marker is never proof that nothing was sent.
     */
    fun leaveLegacySendingWithoutTheMarker(write: StationWrite) {
        val row = pendingRowOf(write)
        val payload = JsonParser.parseString(row.payload).asJsonObject
        payload.remove("dispatched")
        writeSending(row, com.google.gson.Gson().toJson(payload))
    }

    private fun pendingRowOf(write: StationWrite): OutboxEntry =
        db.outboxDao().forKindSync(serverId, RadioOutbox.KIND).firstOrNull { rowOf(it).key == write.key }
            ?: throw AssertionError(diagnostic(Stage.SAVED, write, "no row to leave sending"))

    private fun writeSending(row: OutboxEntry, payload: String) = runBlocking(Dispatchers.IO) {
        if (db.outboxDao().updatePayload(serverId, row.operationId, row.revision, payload) != 1) throw AssertionError("the row was replaced")
        db.outboxDao().updateDelivery(serverId, row.operationId, row.revision, OutboxProcessor.SENDING, row.attempts, row.nextAttemptAt)
    }

    /** The row of [write] as the outbox stores it, for the production calls that take an entry. */
    fun entryOf(write: StationWrite): OutboxEntry =
        db.outboxDao().forKindSync(serverId, RadioOutbox.KIND).firstOrNull { rowOf(it).key == write.key }
            ?: throw AssertionError(diagnostic(Stage.TERMINAL, write, "the row of the write is gone"))

    /** What the Discard action does for a waiting change (`RadioOutbox.discard(entry, epoch)`), in the current epoch. */
    fun discard(write: StationWrite): Boolean {
        val entry = entryOf(write)
        val epoch = changes.current(serverId)
        return runBlocking(Dispatchers.IO) { radioOutbox.discard(entry, epoch) }
    }

    /**
     * What "Keep on this device" does for a waiting new station (`RadioOutbox.keepOnDevice`, which `RadioOutboxBridge`
     * calls), in the current epoch and for the row's exact revision. Returns whether the station was kept.
     */
    fun keepOnDevice(write: StationWrite): Boolean {
        val entry = entryOf(write)
        val epoch = changes.current(serverId)
        return runBlocking(Dispatchers.IO) { radioOutbox.keepOnDevice(serverId, epoch, write.key, entry.revision) }
    }

    /** The stations stored on this device (`source = local`) in the case's database. */
    fun localStations(): List<InternetRadioStationCache> = db.internetRadioStationDao().getLocal()

    /**
     * Why the last delivery attempt of [write] did not deliver (a `RadioDeliveryReason`, kept in the row's payload), or
     * null when the row has none or is gone. Never the payload itself.
     */
    fun reasonOf(write: StationWrite): String? =
        db.outboxDao().forKindSync(serverId, RadioOutbox.KIND).firstOrNull { rowOf(it).key == write.key }
            ?.let { JsonParser.parseString(it.payload).asJsonObject.get("reason")?.takeIf { reason -> !reason.isJsonNull }?.asString }

    /** Whether the row of [write] may be sent now (its next attempt is not after the processor's clock). */
    fun isDue(write: StationWrite): Boolean {
        val row = db.outboxDao().forKindSync(serverId, RadioOutbox.KIND).firstOrNull { rowOf(it).key == write.key } ?: return false
        return row.nextAttemptAt <= clock.now()
    }

    /** Waits (bounded) until the row of [write] may be sent now: what a manual refresh that succeeded does to a backed-off change. Stage ANSWERED. */
    fun awaitDue(write: StationWrite, seconds: Long = DEFAULT_SECONDS) {
        await(Stage.ANSWERED, write, "the row to be due", seconds) { drain(); isDue(write) }
        complete(Stage.ANSWERED)
    }

    // ---- what is known about the radio operations of a server ---------------------------------------------------------

    /** The state the production radio decision gives the list operation for [id] (the case's server by default). Reading it removes legacy records of that profile. */
    @JvmOverloads
    fun listState(id: String = serverId): CapabilityState = RadioCapabilities.forServer(id, profiles).state(RadioCapabilities.LIST)

    /** The operations the profile of [id] records as seen working (names only). */
    @JvmOverloads
    fun supportedOperations(id: String = serverId): Set<String> = profiles.get(id).supportedOperations.keys

    /** The operations the profile of [id] still holds in its older "unsupported" map (names only). */
    @JvmOverloads
    fun legacyUnsupported(id: String = serverId): Set<String> = profiles.get(id).unsupportedOperations.keys

    /**
     * Writes an older "unsupported" record of [operation] into the profile of [id], learnt now under the profile's
     * server version, as a build before the three-state decision would have stored after an odd answer.
     */
    @JvmOverloads
    fun putLegacyUnsupported(operation: String, id: String = serverId) {
        profiles.update(id) { it.copy(unsupportedOperations = it.unsupportedOperations + (operation to UnsupportedOperation(System.currentTimeMillis(), it.serverVersion))) }
    }

    /** What a manual refresh of the radio list ended with: [failed] as the repository reports it, [stations] the names it delivered. */
    class Refresh internal constructor(val failed: Boolean, val stations: List<String>)

    /**
     * The manual refresh of the Radio tab (`RadioRepository.refreshInternetRadioStations`), as the harness wires the
     * repository, with the case's account's client as the app's active one (the route's client rule puts the previous
     * one back when the case ends). Waits (bounded) for the outcome. The request always goes out; an ok answer is
     * remembered as supported and makes the waiting radio changes due.
     */
    fun refreshList(seconds: Long = DEFAULT_SECONDS): Refresh {
        App::class.java.getDeclaredField("subsonic").apply { isAccessible = true }.set(null, live.client(account))
        drain()
        val stations = AtomicReference<List<String>>(emptyList())
        val outcome = AtomicReference<Boolean>()
        repository.refreshInternetRadioStations(
            Consumer { list -> stations.set(list.map { it.name.orEmpty() }) },
            Consumer { failed -> outcome.set(failed) },
        )
        await(Stage.ANSWERED, null, "the manual refresh to report its outcome", seconds) { outcome.get() != null }
        drain()
        return Refresh(outcome.get(), stations.get())
    }

    /** What "Use this match" does (`RadioOutboxBridge.resolve` -> `RadioOutbox.resolveCandidate`), for the row's exact revision. */
    fun resolveCandidate(write: StationWrite): Boolean {
        val entry = entryOf(write)
        val epoch = changes.current(serverId)
        return runBlocking(Dispatchers.IO) { radioOutbox.resolveCandidate(serverId, epoch, write.key, entry.revision) }
    }

    /** The candidate the outbox recorded for an uncertain create, as the overlay entry of [write] shows it (null when none). */
    fun pendingCandidate(write: StationWrite): String? = overlay().firstOrNull { it.pendingKey == write.key }?.pendingCandidate

    /** The pending state the overlay shows for [write] (null when the station is not shown as waiting). */
    fun pendingState(write: StationWrite): String? = overlay().firstOrNull { it.pendingKey == write.key }?.pendingState

    /** What a sign-in does for the waiting changes of the case's server (`OutboxStore.resumeAuthentication`). */
    fun resumeAuthentication() {
        runBlocking(Dispatchers.IO) { store.resumeAuthentication(serverId, clock.now()) }
    }

    /**
     * Replaces the secret of the case's `server` row (an UPDATE: a REPLACE would cascade over the outbox rows). The
     * production write client reads the row for every request, so the next request signs in with it. Never printed.
     */
    fun setSecret(secret: String) {
        val row = db.serverDao().getById(serverId) ?: throw AssertionError("the case's server row is gone")
        db.serverDao().update(row.copy(password = secret))
    }

    /** Adds a second `server` row (the isolation case of INTEG-027): the credentials of [account] under [otherServerId], the route's address. */
    fun addServer(account: ServerUnderTest.Account, otherServerId: String): String {
        db.serverDao().insertNew(live.server(account).copy(serverId = otherServerId))
        addedServers += otherServerId
        return otherServerId
    }

    /**
     * The purge the app runs when a server is deleted or its address or user is changed
     * (`LibraryGraph.mutateServerAndPurge`): the server's epoch fence is closed, the production [LibraryCacheCleaner]
     * cancels the server's sync jobs and calls `LibraryMaintenanceDao.purgeServer`, the fence is reopened. The graph's
     * own extra hooks (favourite registry, change cancellation of the album and artist screens) concern state this
     * harness does not hold. The `server` row is left in place (an address or user change keeps it).
     */
    fun purgeServer(id: String = serverId) {
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
            beginPurge = changes::beginPurge,
            endPurge = changes::endPurge,
        )
        runBlocking(Dispatchers.IO) {
            changes.beginPurge(id)
            try {
                cleaner.purge(id)
            } finally {
                changes.endPurge(id)
            }
        }
    }

    // ---- stage DISPATCHED ------------------------------------------------------------------------------------------

    /**
     * Stage DISPATCHED: waits for the write request of the operation, then checks that exactly one reached the route
     * since the write was saved, as a GET of the operation with [params] present, [absent] parameters missing and the
     * account's user (compared without printing it).
     */
    fun assertDispatched(write: StationWrite, params: Map<String, String>, absent: Set<String> = emptySet()) {
        await(Stage.DISPATCHED, write, "the ${write.operation} request to reach the server") { drain(); writeCount(write) >= 1 }
        val requests = writesOf(write)
        if (requests.size != 1) {
            throw AssertionError(diagnostic(Stage.DISPATCHED, write, "expected exactly one ${write.operation} request"))
        }
        val request = requests.single()
        atStage(Stage.DISPATCHED) {
            val assertions = RequestAssertions.of(request).method("GET").operation(write.operation)
            for ((name, value) in params) assertions.parameter(name, value)
            if (absent.isNotEmpty()) assertions.lacksParameters(*absent.toTypedArray())
            val user = request.requestUrl?.queryParameter("u")
            if (user != account.user) throw AssertionError("the request carries another user than the ${account.role} account's (parameter u)")
        }
    }

    // ---- stage ANSWERED --------------------------------------------------------------------------------------------

    /**
     * Stage ANSWERED: the pass has ended and the answer was confirmed, which the processor shows by acknowledging the
     * row: it is gone. A row left in any state (retry, refused, uncertain, auth, conflict, pending) fails the stage and
     * names its state and attempts. Also checks that the pass did not send the write a second time.
     */
    fun awaitAnswered(write: StationWrite, seconds: Long = DELIVERY_SECONDS) {
        awaitDelivery(seconds)
        drain()
        val row = rowOf(write)
        if (row != null) {
            throw AssertionError(diagnostic(Stage.ANSWERED, write, "the write was not confirmed: the row was left in a state other than acknowledged"))
        }
        if (writeCount(write) != 1) {
            throw AssertionError(diagnostic(Stage.ANSWERED, write, "expected exactly one ${write.operation} request in the whole pass"))
        }
        complete(Stage.ANSWERED)
    }

    /** Waits (bounded) until the write's row is in [state] (INTEG-027 and the LMS case): stage ANSWERED. */
    fun awaitState(write: StationWrite, state: String, seconds: Long = DELIVERY_SECONDS) {
        await(Stage.ANSWERED, write, "the row to be $state", seconds) { drain(); rowOf(write)?.state == state }
        complete(Stage.ANSWERED)
    }

    // ---- stage RECONCILED / TERMINAL ---------------------------------------------------------------------------------

    /**
     * Stage RECONCILED. After a create or an update the cache holds [expected] under [stationId] (the id the server
     * gave, read by the case from the server), a create's temporary key is mapped to it, and the overlay shows the
     * station with no pending state. After a delete the cache no longer holds the station and the overlay no longer
     * shows it. [expected] is null for a delete.
     */
    fun assertReconciled(write: StationWrite, stationId: String, expected: Station?) {
        atStage(Stage.RECONCILED) {
            val cached = db.internetRadioStationDao().getAll(serverId).filter { it.id == stationId }
            val overlay = overlay()
            if (write.action == "delete") {
                if (cached.isNotEmpty()) throw AssertionError("the radio cache still holds the deleted station")
                if (overlay.any { it.id == stationId || it.pendingKey == write.key }) throw AssertionError("the overlay still shows the deleted station")
            } else {
                requireNotNull(expected) { "expected is needed after a create or an update" }
                val cache = cached.singleOrNull() ?: throw AssertionError("the radio cache does not hold the station once (found ${cached.size})")
                if (cache.name != expected.name) throw AssertionError("the cached name is not the confirmed one")
                if (cache.streamUrl != expected.stream) throw AssertionError("the cached stream address is not the confirmed one")
                if (normal(cache.homePageUrl) != normal(expected.homepage)) throw AssertionError("the cached home page is not the confirmed one")
                if (write.action == "create") {
                    val mapped = mappedId(write.key) ?: throw AssertionError("the create's temporary key is not mapped to a station")
                    if (mapped != stationId) throw AssertionError("the create's key is mapped to another station than the server's")
                }
                val shown = overlay.filter { it.id == stationId }
                if (shown.size != 1) throw AssertionError("the overlay does not show the station once (found ${shown.size})")
                if (shown.single().pendingState != null) throw AssertionError("the overlay still shows a pending state for the station")
                if (overlay.any { it.pendingKey == write.key }) throw AssertionError("the overlay still holds the write's key as pending")
            }
        }
        write.stationId = stationId
    }

    /** Stage TERMINAL: no row of the write in any state, and still exactly one request of its operation. */
    fun assertTerminal(write: StationWrite) {
        drain()
        val row = rowOf(write)
        if (row != null) throw AssertionError(diagnostic(Stage.TERMINAL, write, "a row of the write remains"))
        val stray = radioRows().count { it.key == write.key }
        if (stray != 0) throw AssertionError(diagnostic(Stage.TERMINAL, write, "a row of the write remains in the radio kind"))
        if (writeCount(write) != 1) throw AssertionError(diagnostic(Stage.TERMINAL, write, "expected exactly one ${write.operation} request"))
        complete(Stage.TERMINAL)
    }

    /**
     * Runs [block], a case's own assertions for [stage] (for example the raw-client read of SERVER_STATE). A failed
     * assertion is rethrown with the stage, the last completed stage, the row and the request counts around its own
     * message (which the case keeps free of secrets); success completes the stage.
     */
    fun <T> atStage(stage: Stage, write: StationWrite? = null, block: () -> T): T {
        val value = try {
            block()
        } catch (e: AssertionError) {
            throw AssertionError(diagnostic(stage, write, "check failed: ${e.message}"), e)
        }
        complete(stage)
        return value
    }

    /**
     * Runs [block], a case's own assertions that check [stage] without completing it (a check that something did not
     * happen, a count, a state after a pass). A failed assertion is rethrown with the stage, the last completed stage,
     * the row and the request counts around its own message, exactly as [atStage] does; success changes nothing.
     */
    fun <T> checkAt(stage: Stage, write: StationWrite? = null, block: () -> T): T =
        try {
            block()
        } catch (e: AssertionError) {
            throw AssertionError(diagnostic(stage, write, "check failed: ${e.message}"), e)
        }

    // ---- observation -----------------------------------------------------------------------------------------------

    /** The `radio-write` rows of the server (state, attempts, action, key; never the payload). */
    fun radioRows(): List<RadioRow> = db.outboxDao().forKindSync(serverId, RadioOutbox.KIND).map(::rowOf)

    /** The row of [write], or null when it is gone (acknowledged, or never saved). */
    fun rowOf(write: StationWrite): RadioRow? = radioRows().firstOrNull { it.key == write.key }

    private fun rowOf(entry: OutboxEntry): RadioRow {
        val payload = JsonParser.parseString(entry.payload).asJsonObject
        return RadioRow(entry.operationId, entry.state, entry.attempts, entry.revision, payload.get("action").asString, payload.get("key").asString)
    }

    /** The station id a create's temporary [key] is mapped to (`radio-map:<key>`), or null. */
    fun mappedId(key: String): String? {
        val row = runBlocking(Dispatchers.IO) { db.outboxDao().get(serverId, "radio-map:$key") } ?: return null
        return JsonParser.parseString(row.payload).asJsonObject.get("serverId").asString
    }

    /** The cached stations of the server (the radio cache, `source = subsonic`). */
    fun cachedStations(): List<InternetRadioStationCache> =
        db.internetRadioStationDao().getAll(serverId).filter { it.source != InternetRadioStationCache.SOURCE_LOCAL }

    /** What `RadioRepository.savedStations` gives for the server: the cache with the waiting changes applied. Read off the main thread. */
    fun overlay(): List<com.gesaracino.cithara.subsonic.models.InternetRadioStation> {
        val result = AtomicReference<List<com.gesaracino.cithara.subsonic.models.InternetRadioStation>>()
        val failure = AtomicReference<Throwable>()
        val reader = Thread {
            try {
                result.set(repository.savedStations(serverId))
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        reader.start()
        reader.join(TimeUnit.SECONDS.toMillis(20))
        failure.get()?.let { throw AssertionError("reading the overlay failed with ${it.javaClass.simpleName}") }
        return result.get() ?: throw AssertionError("reading the overlay did not end")
    }

    /** The profile the refresher recorded for the server (type, version, extensions). */
    @JvmOverloads
    fun profile(id: String = serverId): ServerProfile = profiles.get(id)

    /** Takes the requests that reached the route since the last call into the harness's record. */
    fun drain() {
        val taken = live.takeRequests()
        if (taken.isEmpty()) return
        synchronized(seen) { taken.forEach { seen += Seen(it, it.requestUrl!!.pathSegments.last()) } }
    }

    private fun writesSeen(operation: String): Int = synchronized(seen) { seen.count { it.operation == operation } }

    private fun writeCount(write: StationWrite): Int = writesSeen(write.operation) - write.writesBefore

    private fun writesOf(write: StationWrite): List<RecordedRequest> =
        synchronized(seen) { seen.filter { it.operation == write.operation }.drop(write.writesBefore).map { it.request } }

    /** The write requests (create, update, delete) the harness has seen since it was opened, by operation name. */
    fun writeRequests(operation: String): List<RecordedRequest> = synchronized(seen) { seen.filter { it.operation == operation }.map { it.request } }

    /** All the operation names seen so far, in order (names only). */
    fun operationsSeen(): List<String> = synchronized(seen) { seen.map { it.operation } }

    // ---- stage bookkeeping and diagnostics --------------------------------------------------------------------------

    private fun complete(stage: Stage) {
        lastStage = stage
    }

    private fun normal(homepage: String?): String? = homepage?.trim()?.takeIf { it.isNotEmpty() }

    private fun diagnostic(stage: Stage, write: StationWrite?, what: String): String {
        val row = write?.let { rowOf(it) }
        val rowText = when {
            write == null -> "rows: ${radioRows().joinToString { "${it.state}/${it.attempts}" }.ifEmpty { "none" }}"
            row == null -> "row: none"
            else -> "row: state=${row.state} attempts=${row.attempts}"
        }
        val writes = if (write != null) "write requests of ${write.operation}: ${writeCount(write)}" else "write requests: ${WRITES.sumOf { writesSeen(it) }}"
        return "$what [stage ${stage.label} not reached; last completed stage: ${lastStage?.label ?: "none"}; $rowText; $writes]"
    }

    private fun await(stage: Stage, write: StationWrite?, what: String, seconds: Long = DEFAULT_SECONDS, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            if (System.nanoTime() > deadline) throw AssertionError(diagnostic(stage, write, "timed out waiting for $what"))
            Thread.sleep(POLL_MILLIS)
        }
    }

    // ---- life cycle --------------------------------------------------------------------------------------------------

    private fun startProfileRefresh(seconds: Long) {
        val refresher = ServerProfileRefresher(
            activeServerId = flowOf(serverId),
            servers = { db.serverDao().getById(it) },
            fetcher = NetworkProfileFetcher(),
            store = profiles,
            legacy = object : LegacyOpenSubsonicFlags {
                override fun write(openSubsonic: Boolean, extensions: List<OpenSubsonicExtension>) {}
                override fun clear() {}
            },
            scope = scope,
            debounceMillis = 0,
        )
        refresherJob = refresher.start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (profiles.get(serverId).refreshedAt <= 0L) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() > deadline) {
                throw AssertionError("the server profile was not recorded within $seconds s (the refresh got no usable answer to ping)")
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    override fun close() {
        try {
            scope.cancel()
        } catch (_: Exception) {
        }
        profiles.remove(serverId)
        addedServers.forEach { profiles.remove(it) }
        INSTANCE_FIELD.set(null, previousInstance)
        try {
            db.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val DEFAULT_SECONDS = 30L
        private const val DELIVERY_SECONDS = 60L
        private const val PROFILE_SECONDS = 30L
        private const val POLL_MILLIS = 25L
        private val WRITES = listOf("createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation")

        private val INSTANCE_FIELD = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

        /**
         * Builds the graph for [account] on [live]'s route. [serverId] is the `server` row's id (default the account's
         * own, `it-<server>-<role>`); a case that wants a row of its own passes another. The profile of that id is
         * cleared first (an earlier case's unsupported-operation records must not leak) and again at [close].
         * [isOffline] is the trigger's offline supplier; [offline] can also be set while the case runs.
         */
        @JvmOverloads
        fun open(
            live: LiveRoute,
            account: ServerUnderTest.Account,
            serverId: String? = null,
            context: Context = ApplicationProvider.getApplicationContext(),
            isOffline: () -> Boolean = { false },
            clock: HarnessClock = HarnessClock(),
        ): RadioOutboxHarness {
            val server = live.server(account).let { if (serverId != null) it.copy(serverId = serverId) else it }
            // Bind LibraryGraph.database (a lazy that keeps its first value for the whole JVM) to the app's own database before it is swapped for a test one that is closed later.
            com.gesaracino.cithara.library.LibraryGraph.database
            val previous = INSTANCE_FIELD.get(null)
            val database = TestDatabases.inMemory(context)
            INSTANCE_FIELD.set(null, database)
            val harness = RadioOutboxHarness(live, account, server.serverId, database, previous, isOffline, clock)
            try {
                ServerProfileStore().remove(server.serverId)
                database.serverDao().insertNew(server)
                harness.startProfileRefresh(PROFILE_SECONDS)
            } catch (t: Throwable) {
                harness.close()
                throw t
            }
            return harness
        }
    }
}
