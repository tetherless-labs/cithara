package com.gesaracino.cithara.i18n

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The car screen follows the phone's language, and no text for it is written in the code. */
@RunWith(AndroidJUnit4::class)
class AndroidAutoItalianTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    private val carTexts = mapOf(
        R.string.aa_albums to "Album",
        R.string.aa_album_most_played to "Album più ascoltati",
        R.string.aa_album_recently_added to "Album aggiunti",
        R.string.aa_artists to "Artisti",
        R.string.aa_home to "Home",
        R.string.aa_made_for_you to "Per te",
        R.string.aa_more to "Altro",
        R.string.aa_music_folder to "Cartelle",
        R.string.aa_playlists to "Playlist",
        R.string.aa_podcast to "Podcast",
        R.string.aa_radio to "Radio",
        R.string.aa_random to "Casuale",
        R.string.aa_genres to "Generi",
        R.string.aa_recent_albums to "Recenti",
        R.string.aa_song_recently_played to "Brani ascoltati",
        R.string.aa_starred to "Preferiti",
        R.string.home_title_starred_albums to "Album preferiti",
        R.string.home_title_starred_artists to "Artisti preferiti",
        R.string.home_title_starred_tracks to "Brani preferiti",
        R.string.aa_instant_mix to "Mix istantaneo",
        R.string.aa_albums_by_artist to "Album per artista",
        R.string.aa_tracks to "Brani",
        R.string.aa_quick_mix to "Mix rapido",
        R.string.aa_my_mix to "Il mio mix",
        R.string.aa_discovery_mix to "Mix di scoperta",
        R.string.aa_by_app to "Creato da Cithara",
        R.string.aa_root_folder to "Cartella principale",
        R.string.aa_downloads_still_work to "I brani scaricati funzionano ancora",
        R.string.aa_sign_in_message to "Accedi a Cithara sul telefono quando puoi farlo in sicurezza",
        R.string.aa_open_app_action to "Apri Cithara",
        R.string.session_instant_mix_start to "Avvia mix istantaneo",
        R.string.session_instant_mix_stop to "Ferma mix istantaneo",
        R.string.bottom_sheet_generating_instant_mix to "Creazione del mix istantaneo…",
        R.string.session_play_pause to "Riproduci/Pausa",
        R.string.player_control_previous to "Precedente",
        R.string.player_control_next to "Successivo",
        R.string.exo_controls_heart_on_description to "Rimuovi dai preferiti",
        R.string.exo_controls_heart_off_description to "Aggiungi ai preferiti",
    )

    @Test
    @Config(qualifiers = "it")
    fun carScreenIsInItalian() {
        for ((id, expected) in carTexts) {
            assertEquals(resources.getResourceEntryName(id), expected, resources.getString(id))
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun carScreenIsInEnglish() {
        assertEquals("By Cithara", resources.getString(R.string.aa_by_app))
        assertEquals("Quick mix", resources.getString(R.string.aa_quick_mix))
        assertEquals("Add to favorites", resources.getString(R.string.exo_controls_heart_off_description))
        assertEquals("Remove from favorites", resources.getString(R.string.exo_controls_heart_on_description))
    }

    @Test
    @Config(qualifiers = "it")
    fun downloadsIsANounInItalian() {
        assertEquals("Scaricati", resources.getString(R.string.download_title_section))
    }

    @Test
    @Config(qualifiers = "en")
    fun downloadsIsANounInEnglish() {
        assertEquals("Downloads", resources.getString(R.string.download_title_section))
    }

    @Test
    fun noCarServiceCodeWritesByCitharaItself() {
        val roots = listOf(
            "src/full/java", "src/libre/java", "src/main/java/com/gesaracino/cithara/service",
            "app/src/full/java", "app/src/libre/java", "app/src/main/java/com/gesaracino/cithara/service",
        ).map { File(it) }.filter { it.isDirectory }
        assertTrue("the service sources were not found", roots.isNotEmpty())
        val offenders = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
                .filter { it.readText().contains("\"By Cithara\"") }.toList()
        }
        assertTrue("\"By Cithara\" is written in: $offenders (use R.string.aa_by_app)", offenders.isEmpty())
    }
}
