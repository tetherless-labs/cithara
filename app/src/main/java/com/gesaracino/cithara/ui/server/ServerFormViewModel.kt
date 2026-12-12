package com.gesaracino.cithara.ui.server

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.gesaracino.cithara.library.server.ServerIds
import com.gesaracino.cithara.model.Server

/**
 * What the server form keeps across a rotation and that its text fields do not: the options that
 * have a dialog instead of a field, the result of the last test, and the server it started from.
 */
class ServerFormViewModel(
    private val checker: ServerConnectionChecker = SystemServerConnectionChecker(),
    private val newId: () -> String = ServerIds::newId,
) : ViewModel() {

    sealed interface Test {
        data object Idle : Test
        data object Running : Test
        data class Done(val status: ServerStatus) : Test
    }

    /** The fields were filled from the server to edit or copy. Done once, so a rotation does not overwrite what was typed. */
    var prefilled = false

    /** The server being edited, null when adding or duplicating. */
    var original: Server? = null

    /** The alias of the client certificate, empty for none. */
    var clientCert = ""

    /** The raw text of the custom headers, empty for none. */
    var customHeaders = ""

    /** The system will no longer ask for "Nearby devices", so the form sends the user to the app settings. */
    var localNetworkNeedsSettings = false

    /** "Test connection" is waiting for the answer to the "Nearby devices" request the tap started. */
    var testWaitsForPermission = false

    /** Whether "Advanced options" is open. Null until the form decided, from the server it opened on. */
    var advancedOpen: Boolean? = null

    private var addedId: String? = null

    /** The id a new server is saved under. It is made once, so pressing the button twice cannot add two servers. */
    fun idForNewServer(): String = addedId ?: newId().also { addedId = it }

    private var generation = 0
    private val _test = MutableLiveData<Test>(Test.Idle)

    val test: LiveData<Test> = _test

    /** Tests [server], and drops the answer if the test was reset or another one started meanwhile. */
    fun runTest(server: Server) {
        val mine = ++generation
        _test.value = Test.Running
        checker.check(server) { status ->
            if (mine == generation) _test.postValue(Test.Done(status))
        }
    }

    /** What was typed changed: the result no longer says anything about it. */
    fun resetTest() {
        if (_test.value == Test.Idle) return
        generation++
        _test.value = Test.Idle
    }
}
