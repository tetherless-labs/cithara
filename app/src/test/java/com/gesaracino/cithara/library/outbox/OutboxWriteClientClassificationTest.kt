package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The classification of an answer to a write, against the Subsonic REST API 1.16.1 error codes and the
 * OpenSubsonic additions (42 unsupported authentication mechanism, 43 conflicting authentication parameters, 44 invalid
 * API key), and HTTP 401 and 403. Not every 40 to 44 and not every 403 means "sign in again".
 */
class OutboxWriteClientClassificationTest {
    private fun write(outcome: ApiOutcome, envelope: Boolean = false) = OutboxWriteClient.classify("r", outcome, envelope)
    private fun read(outcome: ApiOutcome) = OutboxWriteClient.classifyPreRead("r", outcome)

    @Test fun invalidOrExpiredCredentialsAskForASignIn() {
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_40"), write(ApiOutcome.WrongCredentials))
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_44"), write(ApiOutcome.AuthConflict(44)))
        assertEquals(WriteResult.AuthenticationRequired("r", "HTTP_401"), write(ApiOutcome.Http(401)))
    }

    @Test fun anUnsupportedMechanismGoesToTheSignInScreensConsentAndFallbackFlow() {
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_41"), write(ApiOutcome.MethodRefused(41)))
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_42"), write(ApiOutcome.MethodRefused(42)))
    }

    @Test fun conflictingAuthenticationParametersAreAClientErrorNotASignIn() {
        assertEquals(WriteResult.Refused("r", "SUBSONIC_43"), write(ApiOutcome.AuthConflict(43)))
    }

    @Test fun anInsufficientPermissionIsARefusalNeverASignIn() {
        assertEquals(WriteResult.Refused("r", "SUBSONIC_50"), write(ApiOutcome.NotAuthorized))
        assertEquals(WriteResult.Refused("r", "HTTP_403"), write(ApiOutcome.Http(403)))
    }

    @Test fun requestsThatCannotSucceedAsSentAreRefused() {
        assertEquals(WriteResult.Refused("r", "SUBSONIC_10"), write(ApiOutcome.MissingParameter))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_20"), write(ApiOutcome.VersionMismatch(20)))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_30"), write(ApiOutcome.VersionMismatch(30)))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_70"), write(ApiOutcome.NotFound))
        assertEquals(WriteResult.Refused("r", "HTTP_400"), write(ApiOutcome.Http(400)))
        assertEquals(WriteResult.Refused("r", "HTTP_413"), write(ApiOutcome.Http(413)))
    }

    @Test fun aMissingRouteDoesNotSayWhatTheServerDidAndAnUnhandledRequestWaits() {
        for (status in listOf(404, 410, 501)) assertEquals(WriteResult.Uncertain("r", "HTTP_$status"), write(ApiOutcome.Http(status)))
        for (status in listOf(421, 425)) {
            assertEquals(WriteResult.Retryable("r", "HTTP_$status"), write(ApiOutcome.Http(status)))
            assertEquals(WriteResult.Retryable("r", "HTTP_$status"), read(ApiOutcome.Http(status)))
        }
    }

    @Test fun anExpiredTrialIsARefusalAndEveryOtherUnknownCodeStaysUncertain() {
        assertEquals(WriteResult.Refused("r", "SUBSONIC_60"), write(ApiOutcome.ServerError(60, "The trial period is over")))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_60"), write(ApiOutcome.ServerError(60, null), envelope = true))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_60"), read(ApiOutcome.ServerError(60, null)))
        for (code in listOf(0, 7, 59, 61)) assertEquals("error $code", WriteResult.Uncertain("r", "SUBSONIC_$code"), write(ApiOutcome.ServerError(code, null)))
    }

    @Test fun temporaryFailuresRetryAndAmbiguousOutcomesAreNeverResentBlindly() {
        assertEquals(WriteResult.Retryable("r", "HTTP_429"), write(ApiOutcome.Http(429)))
        assertEquals(WriteResult.Retryable("r", "HTTP_503"), write(ApiOutcome.Http(503)))
        assertEquals(WriteResult.Uncertain("r", "HTTP_503"), write(ApiOutcome.Http(503), envelope = true))
        assertEquals(WriteResult.Uncertain("r", "HTTP_408"), write(ApiOutcome.Http(408)))
        assertEquals(WriteResult.Uncertain("r", "HTTP_500"), write(ApiOutcome.Http(500)))
        assertEquals(WriteResult.Uncertain("r", "SUBSONIC_0"), write(ApiOutcome.ServerError(0, "x")))
        assertEquals(WriteResult.Uncertain("r", "MALFORMED"), write(ApiOutcome.Malformed))
        assertEquals(WriteResult.Uncertain("r", "NETWORK"), write(ApiOutcome.Network(java.io.IOException())))
    }

    @Test fun aFailedReadBeforeAnyWriteKeepsTheAuthenticationAndRefusalClassesAndRetriesTheRest() {
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_40"), read(ApiOutcome.WrongCredentials))
        assertEquals(WriteResult.AuthenticationRequired("r", "SUBSONIC_44"), read(ApiOutcome.AuthConflict(44)))
        assertEquals(WriteResult.AuthenticationRequired("r", "HTTP_401"), read(ApiOutcome.Http(401)))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_50"), read(ApiOutcome.NotAuthorized))
        assertEquals(WriteResult.Refused("r", "SUBSONIC_43"), read(ApiOutcome.AuthConflict(43)))
        assertEquals(WriteResult.Refused("r", "HTTP_403"), read(ApiOutcome.Http(403)))
        // Nothing was written: what may pass is retried, not left uncertain.
        for (outcome in listOf(ApiOutcome.Network(java.io.IOException()), ApiOutcome.Http(500), ApiOutcome.Http(408),
            ApiOutcome.ServerError(0, null), ApiOutcome.Malformed)) {
            assertEquals(outcome.toString(), WriteResult.Retryable("r", "READ_FAILED"), read(outcome))
        }
        assertEquals(WriteResult.Retryable("r", "OFFLINE"), read(ApiOutcome.CacheOnly))
    }
}
