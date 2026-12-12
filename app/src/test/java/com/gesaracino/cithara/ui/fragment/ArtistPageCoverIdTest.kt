package com.gesaracino.cithara.ui.fragment

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MEDIA-008 (F-16): the artist page asks `getCoverArt` with the coverArt the server returned; the
 * artist id stands in for it only where the ServerPolicies rule for a bare artist id is active
 * for the active server. Elsewhere there is no request and the placeholder shows.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ArtistPageCoverIdTest {
    private lateinit var store: ServerProfileStore

    @Before
    fun setUp() {
        store = ServerProfileStore(FakeSharedPreferences())
    }

    private fun allowed(serverId: String?) = ArtistPageFragment.isBareArtistIdCoverAllowed(store, serverId)

    // ---- which id, given the policy

    @Test
    fun theCoverArtTheServerReturnedIsAlwaysTheId() {
        assertEquals("ar-1", ArtistPageFragment.artistCoverId("ar-1", "1", false))
        assertEquals("ar-1", ArtistPageFragment.artistCoverId("ar-1", "1", true))
        assertEquals("ar-1", ArtistPageFragment.artistCoverId("ar-1", null, false))
    }

    @Test
    fun withoutACoverArtTheArtistIdIsRequestedOnlyWhereThePolicyIsActive() {
        for (missing in listOf(null, "", "  ")) {
            assertEquals("policy active, coverArt '$missing'", "7", ArtistPageFragment.artistCoverId(missing, "7", true))
            assertNull("policy inactive, coverArt '$missing': no request", ArtistPageFragment.artistCoverId(missing, "7", false))
        }
    }

    @Test
    fun withoutAnyIdThereIsNoRequestWhateverThePolicy() {
        assertNull(ArtistPageFragment.artistCoverId(null, null, true))
        assertNull(ArtistPageFragment.artistCoverId("", " ", true))
        assertNull(ArtistPageFragment.artistCoverId(null, null, false))
    }

    @Test
    fun theRetryWithTheArtistIdAfterAFailureIsOnlyWhereThePolicyIsActive() {
        assertEquals("7", ArtistPageFragment.artistCoverFallbackId("ar-7", "7", true))
        assertNull(ArtistPageFragment.artistCoverFallbackId("ar-7", "7", false))
        assertNull("same id: nothing new to try", ArtistPageFragment.artistCoverFallbackId("7", "7", true))
        assertNull("no coverArt: the id is already the primary one", ArtistPageFragment.artistCoverFallbackId(null, "7", true))
        assertNull(ArtistPageFragment.artistCoverFallbackId("ar-7", null, true))
        assertNull(ArtistPageFragment.artistCoverFallbackId("ar-7", "", true))
    }

    // ---- the policy for the active server

    @Test
    fun noRuleIsActiveWithoutAnActiveServerOrAProfile() {
        assertFalse(allowed(null))
        assertFalse(allowed(""))
        assertFalse("nothing stored for this server", allowed("srv"))
    }

    @Test
    fun theRuleIsActiveForNavidromeOnlyOnceItIsConfirmedAndNeverForOtherServers() {
        val rule = ServerPolicies.byId(ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID)!!
        for (type in listOf("navidrome", "Navidrome")) {
            store.put("nd", ServerProfile(type = type, openSubsonic = true, refreshedAt = 1L))
            // Active exactly when the registry says so: an unconfirmed rule is inactive by default
            // (ARCH-006); LIB-004 alone confirms it, and this assertion then follows without a change.
            assertEquals("type '$type'", rule.confirmed, allowed("nd"))
        }
        for (type in listOf("lms", "ampache", "nextcloud music", "gonic", "something else", null)) {
            store.put("other", ServerProfile(type = type, openSubsonic = true, refreshedAt = 1L))
            assertFalse("type '$type'", allowed("other"))
        }
    }
}
