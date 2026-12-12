package com.gesaracino.cithara.servertest

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Proves the Gradle gate of INTEG-001: this class runs only with `-PserverIt=<server>` and never in
 * the normal unit-test tasks. It reads the system properties set by app/build.gradle and contacts
 * no server.
 */
class ServerGateSmokeTest {

    @Test
    fun serverIsNamedByTheGate() {
        val server = System.getProperty("cithara.serverIt.server")
        println("serverIt.server=$server")
        println("serverIt.baseUrl=${System.getProperty("cithara.serverIt.baseUrl")}")
        println("serverIt.secretsFile=${System.getProperty("cithara.serverIt.secretsFile")}")
        println("serverIt.record=${System.getProperty("cithara.serverIt.record")}")
        assertFalse("cithara.serverIt.server is not set", server.isNullOrBlank())
    }
}
