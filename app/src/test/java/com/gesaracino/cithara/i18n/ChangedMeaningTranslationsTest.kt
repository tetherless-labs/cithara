package com.gesaracino.cithara.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * F-032: a translation that says something other than the English text is worse than none. When
 * the English meaning of a string changes in place (same id), the old translations must be
 * rewritten. Every language is translated now, so this test no longer asks for a translation to be
 * absent; it keeps a table of the OLD texts and fails when one of them comes back.
 *
 * To add an entry: take the outdated text from git (`git show <commit>:app/src/main/res/<folder>/
 * strings.xml`) and add a row to [OLD_STRINGS] with the folder, the string name and the text exactly
 * as it appears between the tags (escapes such as `\'` and `\n` stay as written in the file). For
 * the first item of a bitrate list, whose meaning changed from "Original" to "Server default", add
 * the old word to [OLD_BITRATE_FIRST_ITEMS].
 *
 * Italian is maintained with the English text and is not checked here.
 */
class ChangedMeaningTranslationsTest {

    private val resDir = File("src/main/res")

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private fun elementsOf(folder: String): List<Element> =
        File(resDir, folder).listFiles { f -> f.extension == "xml" }!!.flatMap { parse(it).elements() }

    private class OldString(val folder: String, val name: String, val text: String)

    private companion object {
        /** "The song page / requires restart" became "the player, from the next song". */
        const val SONG_RATING = "settings_song_rating_summary"

        /** The French text described the rating, not the track number. */
        const val TRACK_NUMBER = "settings_track_number_summary"

        /** The Latin American Spanish text mentioned only the favourite, not the rating. */
        const val ITEM_RATING = "settings_item_rating_summary"

        // Texts as they stood in main 4ac90603 (git show 4ac90603:app/src/main/res/<folder>/strings.xml).
        val OLD_STRINGS: List<OldString> = listOf(
            OldString("values-az", SONG_RATING, """Aktiv olduqda mahnı səhifəsində mahnının 5 ulduzlu qiymətini göstərir\n\n*Tətbiqin yenidən başladılması tələb olunur"""),
            OldString("values-b+es+419", SONG_RATING, """Si está activado, mostrará la valoración de 5 estrellas para cada canción en las listas\n\n*Reinicia la aplicación para tenga efecto"""),
            OldString("values-ca", SONG_RATING, """Si s\'habilita, es mostra la valoració de 5 estrelles d\'una pista a la pàgina de la cançó.\n\n*Cal reiniciar l\'aplicació"""),
            OldString("values-de", SONG_RATING, """Zeigt eine 5-Sterne-Bewertung in der Übersicht für das aktuelle Lied an (Neustart der App nötig)"""),
            OldString("values-es-rES", SONG_RATING, """Si se habilita, muestra la valoración de la pista como barra de 5 estrellas en la página del control de reproducción.\n\n*Requiere reiniciar la aplicación"""),
            OldString("values-eu", SONG_RATING, """Gaituta badago, 5 izarreko balorazioa erakusten du abestiaren orrian\n\n*Aplikazioa berrabiarazi behar da"""),
            OldString("values-fr", SONG_RATING, """Si activé, rend visible la note de la piste sur sa page\n\n*Nécessite le redémarrage de l\'application"""),
            OldString("values-ja", SONG_RATING, """有効にすると、曲のページでトラックの5段階評価が表示されます\n\n※アプリの再起動が必要です"""),
            OldString("values-ko", SONG_RATING, """활성화 시, 별점이 음악 페이지에서 숨겨집니다 \n*다시 시작이 필요합니다"""),
            OldString("values-pl", SONG_RATING, """Jeżeli włączone, pokazuje ocenę w 5 gwiazdkach dla utworu na stronie piosenki\n\n*Wymaga ponownego uruchomienia aplikacji"""),
            OldString("values-ro", SONG_RATING, """Dacă este activat, afișează evaluarea cu 5 stele pentru piesă pe pagina cântecului\n\n*Necesită restartarea aplicației"""),
            OldString("values-ru", SONG_RATING, """Отображать 5-звёздочный рейтинг на странице трека.\n*Требуется перезапуск"""),
            OldString("values-sv", SONG_RATING, """Visa låtens betyg på en femstjärnig skala på låtsidan\n\n*Kräver omstart av appen"""),
            OldString("values-tr", SONG_RATING, "\" \""),
            OldString("values-zh", SONG_RATING, """启用后歌曲详情页将显示五星评分。\n\n*需重启应用后生效"""),
            OldString("values-zh-rTW", SONG_RATING, """啟用後歌曲詳情頁將顯示五星評分。\n\n*需重啟應用程式後生效"""),
            OldString("values-fr", TRACK_NUMBER, """Si activé, rend visible la note de la piste en cours de lecture"""),
            OldString("values-b+es+419", ITEM_RATING, """Si está activado, mostrará si la canción esta marcada como favorita en las listas."""),
            // the car texts gained a safety instruction (texts as in 6d473086)
            OldString("values-az", "aa_sign_in_message", """Telefonunuzda Cithara-ya daxil olun"""),
            OldString("values-az", "session_trial_ended", """Cithara sınaq müddətiniz bitib. Kilidi açmaq üçün telefonunuzda Cithara-nı açın."""),
            OldString("values-b+es+419", "aa_sign_in_message", """Inicia sesión en Cithara en tu teléfono"""),
            OldString("values-b+es+419", "session_trial_ended", """Tu prueba de Cithara terminó. Abre Cithara en tu teléfono para desbloquearla."""),
            OldString("values-ca", "aa_sign_in_message", """Inicieu la sessió a Cithara al telèfon"""),
            OldString("values-ca", "session_trial_ended", """La prova de Cithara ha acabat. Obriu Cithara al telèfon per desbloquejar-la."""),
            OldString("values-de", "aa_sign_in_message", """Melde dich auf deinem Smartphone bei Cithara an"""),
            OldString("values-de", "session_trial_ended", """Deine Testphase von Cithara ist beendet. Öffne Cithara auf deinem Smartphone, um es freizuschalten."""),
            OldString("values-es-rES", "aa_sign_in_message", """Inicia sesión en Cithara en tu teléfono"""),
            OldString("values-es-rES", "session_trial_ended", """Tu prueba de Cithara ha terminado. Abre Cithara en tu teléfono para desbloquearla."""),
            OldString("values-eu", "aa_sign_in_message", """Hasi saioa Citharan zure telefonoan"""),
            OldString("values-eu", "session_trial_ended", """Cithararen proba amaitu da. Ireki Cithara zure telefonoan desblokeatzeko."""),
            OldString("values-fr", "aa_sign_in_message", """Connectez-vous à Cithara sur votre téléphone"""),
            OldString("values-fr", "session_trial_ended", """Votre essai de Cithara est terminé. Ouvrez Cithara sur votre téléphone pour le déverrouiller."""),
            OldString("values-ja", "aa_sign_in_message", """スマートフォンでCitharaにサインインしてください"""),
            OldString("values-ja", "session_trial_ended", """Citharaの試用期間が終了しました。ロックを解除するには、スマートフォンでCitharaを開いてください。"""),
            OldString("values-ko", "aa_sign_in_message", """휴대폰에서 Cithara에 로그인하세요"""),
            OldString("values-ko", "session_trial_ended", """Cithara 체험이 종료되었습니다. 휴대폰에서 Cithara를 열어 잠금을 해제하세요."""),
            OldString("values-pl", "aa_sign_in_message", """Zaloguj się do Cithara na telefonie"""),
            OldString("values-pl", "session_trial_ended", """Twój okres próbny Cithara dobiegł końca. Otwórz Cithara na telefonie, aby ją odblokować."""),
            OldString("values-pt", "aa_sign_in_message", """Entre no Cithara no seu celular"""),
            OldString("values-pt", "session_trial_ended", """Seu teste do Cithara terminou. Abra o Cithara no celular para desbloqueá-lo."""),
            OldString("values-ro", "aa_sign_in_message", """Autentificați-vă în Cithara pe telefon"""),
            OldString("values-ro", "session_trial_ended", """Perioada de probă Cithara s-a încheiat. Deschideți Cithara pe telefon pentru a o debloca."""),
            OldString("values-ru", "aa_sign_in_message", """Войдите в Cithara на телефоне"""),
            OldString("values-ru", "session_trial_ended", """Пробный период Cithara закончился. Откройте Cithara на телефоне, чтобы разблокировать её."""),
            OldString("values-sv", "aa_sign_in_message", """Logga in på Cithara på din telefon"""),
            OldString("values-sv", "session_trial_ended", """Din provperiod för Cithara är slut. Öppna Cithara på telefonen för att låsa upp det."""),
            OldString("values-tr", "aa_sign_in_message", """Telefonunuzda Cithara\'da oturum açın"""),
            OldString("values-tr", "session_trial_ended", """Cithara deneme süreniz sona erdi. Kilidini açmak için telefonunuzda Cithara\'yı açın."""),
            OldString("values-zh", "aa_sign_in_message", """请在手机上登录 Cithara"""),
            OldString("values-zh", "session_trial_ended", """您的 Cithara 试用已结束。请在手机上打开 Cithara 进行解锁。"""),
            OldString("values-zh-rTW", "aa_sign_in_message", """請在手機上登入 Cithara"""),
            OldString("values-zh-rTW", "session_trial_ended", """你的 Cithara 試用已結束。請在手機上開啟 Cithara 來解鎖。"""),
        )

        /** The first item of the three bitrate lists meant "Original" (no limit); it is "Server default" now. */
        val OLD_BITRATE_FIRST_ITEMS: Map<String, String> = mapOf(
            "values-az" to "Orijinal",
            "values-b+es+419" to "Original",
            "values-ca" to "Original",
            "values-de" to "Original",
            "values-es-rES" to "Original",
            "values-fr" to "Original",
            "values-ja" to "オリジナル",
            "values-ko" to "원본",
            "values-pl" to "Oryginalny",
            "values-pt" to "Original",
            "values-ro" to "Original",
            "values-ru" to "Оригинал",
            "values-sv" to "Original",
            "values-tr" to "Orjinal",
            "values-zh" to "原始",
            "values-zh-rTW" to "原始",
        )

        val BITRATE_LISTS = Regex("max_bitrate_(wifi|mobile|download)_list_titles")
    }

    @Test
    fun theTableFoldersExist() {
        val folders = OLD_STRINGS.map { it.folder } + OLD_BITRATE_FIRST_ITEMS.keys
        val missing = folders.distinct().filterNot { File(resDir, it).isDirectory }
        assertTrue("folders of the table that do not exist: $missing", missing.isEmpty())
    }

    @Test
    fun outdatedStringTextsDoNotComeBack() {
        val problems = mutableListOf<String>()
        for (old in OLD_STRINGS) {
            val current = elementsOf(old.folder)
                .firstOrNull { it.tagName == "string" && it.getAttribute("name") == old.name }
                ?.textContent?.trim()
            if (current == old.text.trim()) {
                problems += "${old.folder}: ${old.name} is the outdated text again: $current"
            }
        }
        assertTrue("these translations have an out-of-date meaning:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /** The first bitrate entry changed from "Original" (no limit) to "Server default". */
    @Test
    fun bitrateListsDoNotStartWithTheOldOriginalOrTheEnglishServerDefault() {
        val problems = mutableListOf<String>()
        for ((folder, oldWord) in OLD_BITRATE_FIRST_ITEMS) {
            val arrays = elementsOf(folder).filter { it.tagName == "string-array" && BITRATE_LISTS.matches(it.getAttribute("name")) }
            if (arrays.size != 3) problems += "$folder: ${arrays.size} bitrate lists, expected 3"
            for (array in arrays) {
                val first = array.elements().firstOrNull { it.tagName == "item" }?.textContent?.trim()
                val name = array.getAttribute("name")
                if (first == oldWord) problems += "$folder: $name starts with the old \"$oldWord\" again"
                if (first == "Server default") problems += "$folder: $name starts with the English \"Server default\""
            }
        }
        assertTrue(
            "the first bitrate entry means \"Server default\" now, not \"Original\":\n" + problems.joinToString("\n"),
            problems.isEmpty(),
        )
    }
}
