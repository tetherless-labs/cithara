package com.gesaracino.cithara.repository

import com.gesaracino.cithara.core.network.FailureCause
import com.google.gson.JsonSyntaxException
import com.google.gson.stream.MalformedJsonException
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Test

/** A pull says "Couldn't update" for an answer that cannot be read, on every screen, and never that none came. */
class NoListReasonTest {
    @Test
    fun whatCannotBeReadIsAnAnswerOfTheServer() {
        for (failure in listOf(MalformedJsonException("malformed"), JsonSyntaxException("not an object"))) {
            assertEquals(failure.toString(), NoListReason.Unreadable, NoListReason.of(failure))
        }
    }

    @Test
    fun anInputOutputFailureIsNoAnswer() {
        for (failure in listOf(ConnectException("refused"), SocketTimeoutException("timeout"), EOFException("cut off"))) {
            assertEquals(failure.toString(), NoListReason.NoAnswer(FailureCause.of(failure)), NoListReason.of(failure))
        }
    }
}
