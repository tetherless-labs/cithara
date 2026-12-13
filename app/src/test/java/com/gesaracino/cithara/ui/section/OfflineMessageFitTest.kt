package com.gesaracino.cithara.ui.section

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.NetworkTransport
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.ui.offline.OfflineStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * "You're offline, and nothing is saved on your device yet" is longer than the old texts. It must
 * wrap, never be cut, in the section notice (under a section's title) and in the screen message
 * (under the empty-state illustration), also with a large font and a narrow window (OFM-1).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the legacy shadows measure every string as 0
class OfflineMessageFitTest {
    private fun context(fontScale: Float): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration).apply { this.fontScale = fontScale }
        return ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun layOut(root: View, width: Int, height: Int) {
        root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private fun assertWrapped(message: TextView, where: String, widthPx: Int) {
        val layout = message.layout
        assertTrue("$where: the text is laid out", layout != null)
        assertEquals("$where: no line limit", Int.MAX_VALUE, message.maxLines)
        assertEquals("$where: not shortened", null, message.ellipsize)
        for (line in 0 until layout.lineCount) {
            assertEquals("$where: line $line is not cut", 0, layout.getEllipsisCount(line))
        }
        assertTrue("$where: wraps onto more than one line (${layout.lineCount})", layout.lineCount > 1)
        assertTrue("$where: inside its width (${message.width} of $widthPx)", message.width <= widthPx)
        assertTrue("$where: all of it is drawn (height ${message.height} for ${layout.height})", message.height >= layout.height)
    }

    // ---- the screen message, under the illustration

    private fun screenMessageFits(fontScale: Float, widthDp: Int, heightDp: Int) {
        val context = context(fontScale)
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_genre_catalogue, FrameLayout(context), false)
        val list = root.findViewById<View>(R.id.genre_catalogue_recycler_view)
        val emptyState = root.findViewById<View>(R.id.genre_catalogue_empty_layout)
        val message = root.findViewById<TextView>(R.id.genre_catalogue_message_text_view)
        val notice = root.findViewById<TextView>(R.id.genre_catalogue_notice_text_view)
        ScreenViews.apply(SectionState.UNAVAILABLE_OFFLINE, list, emptyState, message, notice)

        layOut(root, dp(context, widthDp), dp(context, heightDp))

        assertEquals(context.getString(R.string.section_offline_nothing_saved), message.text.toString())
        assertWrapped(message, "screen message at font scale $fontScale, ${widthDp}dp", emptyState.width)
        assertTrue("the message is inside the window",
            emptyState.top + message.bottom <= dp(context, heightDp))
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theScreenMessageWrapsAtTheNormalFontSize() = screenMessageFits(1.0f, 360, 640)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theScreenMessageWrapsAtTheLargestFontSize() = screenMessageFits(2.0f, 360, 640)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianScreenMessageWrapsInANarrowWindowWithALargeFont() = screenMessageFits(1.5f, 320, 568)

    // ---- the saved-only notice (OUX-2.01), over a list that is shown

    private fun savedOnlyNoticeFits(fontScale: Float, widthDp: Int, heightDp: Int, @androidx.annotation.StringRes text: Int = R.string.section_saved_only) {
        val context = context(fontScale)
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_genre_catalogue, FrameLayout(context), false)
        val list = root.findViewById<View>(R.id.genre_catalogue_recycler_view)
        val emptyState = root.findViewById<View>(R.id.genre_catalogue_empty_layout)
        val message = root.findViewById<TextView>(R.id.genre_catalogue_message_text_view)
        val notice = root.findViewById<TextView>(R.id.genre_catalogue_notice_text_view)
        ScreenViews.apply(SectionState.DATA_SAVED_ONLY, list, emptyState, message, notice, 0, false, text)

        layOut(root, dp(context, widthDp), dp(context, heightDp))

        assertEquals(context.getString(text), notice.text.toString())
        val layout = notice.layout
        assertTrue("the notice is laid out", layout != null)
        for (line in 0 until layout.lineCount) {
            assertEquals("line $line is not cut", 0, layout.getEllipsisCount(line))
        }
        assertEquals("no line limit", Int.MAX_VALUE, notice.maxLines)
        assertTrue("inside the window (${notice.width} of ${dp(context, widthDp)})", notice.width <= dp(context, widthDp))
        assertTrue("all of it is drawn (height ${notice.height} for ${layout.height})", notice.height >= layout.height)
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSavedOnlyNoticeWrapsAtTheLargestFontSize() = savedOnlyNoticeFits(2.0f, 360, 640)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianSavedOnlyNoticeWrapsInANarrowWindowWithALargeFont() {
        savedOnlyNoticeFits(2.0f, 320, 568)
        assertEquals("Mostro ciò che è salvato su questo telefono", context(1.0f).getString(R.string.section_saved_only))
    }

    // The screen-specific saved-only notices of OUX-2.04 (songs, downloaded songs, albums).

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSavedSongsNoticeWrapsAtTheLargestFontSize() = savedOnlyNoticeFits(2.0f, 360, 640, R.string.section_saved_only_songs)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theDownloadedSongsNoticeWrapsAtTheLargestFontSize() = savedOnlyNoticeFits(2.0f, 360, 640, R.string.section_saved_only_downloaded_songs)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSavedAlbumsNoticeWrapsAtTheLargestFontSize() = savedOnlyNoticeFits(2.0f, 360, 640, R.string.section_saved_only_albums)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianSavedNoticesWrapInANarrowWindowWithALargeFont() {
        savedOnlyNoticeFits(2.0f, 320, 568, R.string.section_saved_only_songs)
        savedOnlyNoticeFits(2.0f, 320, 568, R.string.section_saved_only_downloaded_songs)
        savedOnlyNoticeFits(2.0f, 320, 568, R.string.section_saved_only_albums)
    }

    // ---- the server list's offline line (OUX-2.08)

    private fun serverListLineFits(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_login, FrameLayout(context), false)
        val line = root.findViewById<TextView>(R.id.server_list_offline_line)
        line.visibility = View.VISIBLE
        layOut(root, dp(context, widthDp), dp(context, 800))

        assertEquals(context.getString(R.string.server_list_offline_line), line.text.toString())
        val layout = line.layout
        assertTrue("the line is laid out", layout != null)
        for (i in 0 until layout.lineCount) assertEquals("line $i is not cut", 0, layout.getEllipsisCount(i))
        assertEquals("no line limit", Int.MAX_VALUE, line.maxLines)
        assertTrue("all of it is drawn (height ${line.height} for ${layout.height})", line.height >= layout.height)
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theServerListOfflineLineWrapsAtTheLargestFontSize() = serverListLineFits(2.0f, 360)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianServerListOfflineLineWrapsInANarrowWindowWithALargeFont() = serverListLineFits(1.5f, 320)

    // ---- the section notice, under a section's title

    private fun sectionNoticeFits(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val notice = TextView(context, null, 0, R.style.SectionNotice)
        val sector = FrameLayout(context)
        val content = View(context)
        sector.addView(notice)
        SectionViews.apply(SectionState.UNAVAILABLE_OFFLINE, sector, content, notice)

        // What the layouts give a notice: the full width less the screen margin on both sides.
        val margin = context.resources.getDimensionPixelSize(R.dimen.screen_margin)
        val width = dp(context, widthDp) - 2 * margin
        notice.layoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)
        notice.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        notice.layout(0, 0, notice.measuredWidth, notice.measuredHeight)

        assertEquals(context.getString(R.string.section_offline_nothing_saved), notice.text.toString())
        assertWrapped(notice, "section notice at font scale $fontScale, ${widthDp}dp", width)
        assertTrue("it is at least the placeholder box", notice.height >= context.resources.getDimensionPixelSize(R.dimen.section_placeholder_min_height))
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSectionNoticeWrapsAtTheNormalFontSize() = sectionNoticeFits(1.0f, 360)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSectionNoticeWrapsAtTheLargestFontSize() = sectionNoticeFits(2.0f, 360)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianSectionNoticeWrapsInANarrowWindowWithALargeFont() = sectionNoticeFits(1.5f, 320)

    // ---- the offline sheet's texts (OUX-1.03), cut nowhere

    private fun sheetTextsFit(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val root = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_offline_details, FrameLayout(context), false)
        val title = root.findViewById<TextView>(R.id.offline_title)
        val body = root.findViewById<TextView>(R.id.offline_body)
        val network = root.findViewById<TextView>(R.id.offline_network)
        val name = "Navidrome at home"
        val statuses = listOf(
            ConnectionStatus.NoNetwork,
            ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT),
            ConnectionStatus.Unreachable(FailureCause.HOST_NOT_FOUND),
            ConnectionStatus.Unreachable(FailureCause.TLS),
            ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)),
            ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic),
        )
        val networks = listOf(
            NetworkSnapshot(1, NetworkTransport.CELLULAR, validated = false, captivePortal = false, metered = true),
            NetworkSnapshot(1, NetworkTransport.CELLULAR, validated = false, captivePortal = true, metered = true),
        )
        for (status in statuses) for (snapshot in networks) {
            val text = OfflineStatusText.of(status, snapshot, name)
            title.text = if (text.titleTakesName) context.getString(text.title, name) else context.getString(text.title)
            body.text = if (text.httpStatus != null) context.getString(text.body, text.httpStatus) else context.getString(text.body)
            network.setText(text.network)

            val width = dp(context, widthDp)
            root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)

            for ((label, view) in listOf("title" to title, "body" to body, "network" to network)) {
                val where = "$label of $status at font scale $fontScale, ${widthDp}dp"
                val layout = view.layout
                assertTrue("$where: laid out", layout != null)
                for (line in 0 until layout.lineCount) {
                    assertEquals("$where: line $line is not cut", 0, layout.getEllipsisCount(line))
                }
                assertTrue("$where: inside the window (${view.width} of $width)", view.width <= width)
                assertTrue("$where: all of it is drawn (height ${view.height} for ${layout.height})", view.height >= layout.height)
            }
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theSheetTextsWrapAtTheLargestFontSize() = sheetTextsFit(2.0f, 360)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianSheetTextsWrapInANarrowWindowWithTheLargestFont() = sheetTextsFit(2.0f, 320)

    // ---- the sheet's "Changes waiting to sync (N)" row and a row of that list (OUX-3.09), cut nowhere

    private fun waitingRowsFit(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val width = dp(context, widthDp)
        val sheet = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_offline_details, FrameLayout(context), false)
        val row = sheet.findViewById<TextView>(R.id.offline_waiting_changes)
        row.visibility = View.VISIBLE
        row.text = context.resources.getQuantityString(R.plurals.pending_changes_count, 128, 128)
        val item = LayoutInflater.from(context).inflate(R.layout.item_pending_change, FrameLayout(context), false)
        item.findViewById<TextView>(R.id.pending_change_kind).setText(R.string.pending_change_kind_queue)
        item.findViewById<TextView>(R.id.pending_change_name).text = "A long song title that does not fit on one line of a narrow window"
        item.findViewById<TextView>(R.id.pending_change_state).setText(R.string.pending_change_state_refused)
        for (root in listOf(sheet, item)) {
            root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        val views = listOf(
            "count row" to row,
            "kind" to item.findViewById<TextView>(R.id.pending_change_kind),
            "state" to item.findViewById<TextView>(R.id.pending_change_state),
            "retry" to item.findViewById<TextView>(R.id.pending_change_retry),
            "discard" to item.findViewById<TextView>(R.id.pending_change_discard),
        )
        for ((label, view) in views) {
            val where = "$label at font scale $fontScale, ${widthDp}dp"
            val layout = view.layout
            assertTrue("$where: laid out", layout != null)
            for (line in 0 until layout.lineCount) assertEquals("$where: line $line is not cut", 0, layout.getEllipsisCount(line))
            assertTrue("$where: inside the window (${view.width} of $width)", view.width <= width)
            assertTrue("$where: all of it is drawn (height ${view.height} for ${layout.height})", view.height >= layout.height)
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theWaitingChangesRowsWrapAtTheLargestFontSize() = waitingRowsFit(2.0f, 360)

    @Test @Config(qualifiers = "it-w320dp-h568dp")
    fun theItalianWaitingChangesRowsWrapInANarrowWindowWithTheLargestFont() = waitingRowsFit(2.0f, 320)

    // ---- the refused-rating messages in the message bar, which shows two lines at most (OUX-3.09)

    private fun ratingMessagesFit(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val title = "The Dark Side of the Moon Live" // 30 characters
        messagesFit(context, fontScale, widthDp, listOf(
            context.getString(R.string.rating_refused_named, title),
            context.getString(R.string.rating_clear_unsupported_named, title),
            context.getString(R.string.rating_refused),
            context.getString(R.string.rating_clear_unsupported),
        ))
    }

    // "<server> isn't answering yet. Still waiting for it…" (OUX-3.03), with a 30-character server name.
    private fun serverNotAnsweringYetFits(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val server = "Navidrome at the lake house..." // 30 characters
        assertEquals(30, server.length)
        messagesFit(context, fontScale, widthDp, listOf(
            context.getString(R.string.server_not_answering_yet, server),
            context.getString(R.string.server_not_answering_yet_no_name),
        ))
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theServerNotAnsweringYetMessageFitsTheMessageBar() = serverNotAnsweringYetFits(1.0f, 360)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theServerNotAnsweringYetMessageFitsTheMessageBarWithALargerFont() = serverNotAnsweringYetFits(1.15f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianServerNotAnsweringYetMessageFitsTheMessageBar() = serverNotAnsweringYetFits(1.0f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianServerNotAnsweringYetMessageFitsTheMessageBarWithALargerFont() = serverNotAnsweringYetFits(1.15f, 360)

    // "Playback stopped: this song isn't available offline." (COR-45) is the media notification's content text (one line,
    // shortened by the system) and the session's error text. The popup of a song that did not play is a message bar:
    // "You're offline. Couldn't play this song." and "Couldn't play this song." with each reason's sentence. The bar
    // measure here is a conservative stand-in (no action beside the text, two lines at 360 dp).
    private fun playbackStoppedFits(fontScale: Float, widthDp: Int) {
        val context = context(fontScale)
        val thisSong = context.getString(R.string.playback_stopped_offline_this_song)
        val popups = com.gesaracino.cithara.util.PlaybackFailureReason.entries.map {
            com.gesaracino.cithara.ui.feedback.PlaybackFailureText.text(context, it, if (it == com.gesaracino.cithara.util.PlaybackFailureReason.SERVER_ERROR) 60 else null)
        }
        messagesFit(context, fontScale, widthDp, listOf(thisSong) + popups)
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun thePlaybackStoppedMessagesFit() = playbackStoppedFits(1.0f, 360)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun thePlaybackStoppedMessagesFitWithALargerFont() = playbackStoppedFits(1.15f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianPlaybackStoppedMessagesFit() = playbackStoppedFits(1.0f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianPlaybackStoppedMessagesFitWithALargerFont() = playbackStoppedFits(1.15f, 360)

    private fun messagesFit(context: Context, fontScale: Float, widthDp: Int, texts: List<String>) {
        for (text in texts) {
            val bar = com.google.android.material.snackbar.Snackbar.make(FrameLayout(context), text, 0)
            val view = bar.view
            val width = dp(context, widthDp) - 2 * dp(context, 8)
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val message = view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
            val layout = message.layout
            val where = "\"$text\" at font scale $fontScale, ${widthDp}dp"
            assertTrue("$where: laid out", layout != null)
            assertTrue("$where: needs ${layout.lineCount} lines, the bar shows ${message.maxLines}", layout.lineCount <= message.maxLines)
            for (line in 0 until layout.lineCount) assertEquals("$where: line $line is not cut", 0, layout.getEllipsisCount(line))
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theRatingMessagesFitTheMessageBar() = ratingMessagesFit(1.0f, 360)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theRatingMessagesFitTheMessageBarWithALargerFont() = ratingMessagesFit(1.15f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianRatingMessagesFitTheMessageBar()= ratingMessagesFit(1.0f, 360)

    @Test @Config(qualifiers = "it-w360dp-h640dp")
    fun theItalianRatingMessagesFitTheMessageBarWithALargerFont() = ratingMessagesFit(1.15f, 360)

    // ---- the layouts put no limit on the message

    @Test
    fun noLayoutLimitsTheLinesOrShortensAnOfflineMessage() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val layouts = listOf("layout", "layout-land").flatMap { dir ->
            File(root, "src/main/res/$dir").listFiles { f -> f.extension == "xml" }!!.toList()
        }
        var checked = 0
        for (file in layouts) {
            val text = file.readText()
            // Each <TextView ... /> element that shows the message, as text or as a preview.
            for (element in Regex("""<TextView\b[^>]*?/>""", RegexOption.DOT_MATCHES_ALL).findAll(text).map { it.value }) {
                if (!element.contains("@string/section_offline_nothing_saved")) continue
                checked++
                val where = "${file.parentFile.name}/${file.name}"
                assertTrue("$where: uses the notice or message style",
                    element.contains("@style/SectionNotice") || element.contains("@style/EmptyStateText"))
                for (limit in listOf("android:maxLines", "android:ellipsize", "android:singleLine", "android:lines", "android:maxLength")) {
                    assertTrue("$where: sets no $limit on the offline message", !element.contains(limit))
                }
            }
        }
        assertTrue("found the offline messages of the layouts ($checked)", checked >= 30)
    }
}
