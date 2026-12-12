package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Test

class HeartFailureActionTest {
    @Test
    fun aRefusalFails() {
        assertEquals(HeartFailureAction.FAIL, heartFailureAction(refused = true, httpOk = true))
    }

    @Test
    fun aNon2xxWithoutRefusalIsQueued() {
        assertEquals(HeartFailureAction.QUEUE, heartFailureAction(refused = false, httpOk = false))
    }

    @Test
    fun noAnswerAtAllIsQueued() {
        // onFailure carries no response, so the caller passes httpOk = false.
        assertEquals(HeartFailureAction.QUEUE, heartFailureAction(refused = false, httpOk = false))
    }

    @Test
    fun aRefusalIsFinalWhateverTheHttpStatus() {
        assertEquals(HeartFailureAction.FAIL, heartFailureAction(refused = true, httpOk = false))
    }
}
