package com.gesaracino.cithara.library.playlist

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy

// The visibility of a playlist is changed by the user's choice only (BS-000-713, BS-000-405, BS-000-740). Words used
// here: F, the visibility in the answer read right before a write; W, the visibility an edit itself names; B, the one
// the phone knew when an edit with W was queued. Null means unknown.

/**
 * The user's choice, stored with each waiting edit it was made for. [chosen] is the visibility the edits are applied
 * with; [expected] the one the server is expected to have, first the one that was shown; [own] says that [expected]
 * comes from a confirmed write of the app; [every] that it was asked for a server that does not keep the visibility by
 * itself, so that it was made for every change. [neverStated] that no answer has stated the playlist's visibility since
 * the choice was asked, the one the card showed included; a stored choice without it counts as stated.
 */
@Keep
data class PlaylistConsent(val id: String, val chosen: Boolean, val expected: Boolean?, val own: Boolean = false,
    val every: Boolean = false, val neverStated: Boolean = false)

/** Why the edits of a playlist wait for the user (the reason on the card of the playlist page). */
enum class PlaylistVisibilityReason {
    /** The server makes a playlist public or private with every change. */
    EVERY_CHANGE,
    /** The server's behaviour is not established: the app cannot say that the change keeps the visibility. */
    NOT_GUARANTEED,
    /** The whole song list has to be written again, which can make the playlist public. */
    WHOLE_LIST,
    /** The edits would make the playlist public. */
    WOULD_PUBLISH,
    /** The edits would make the playlist private. */
    WOULD_MAKE_PRIVATE,
}

/**
 * What the card of the playlist page needs for edits that wait for the user. [shown] is the visibility the server had
 * when the app last checked (null: not known). [changes] is how many waiting changes one choice covers, and [token]
 * names exactly those rows: a choice is stored only for them. [mayMakePrivate] is false when one of them writes the
 * whole song list on a server that can make the playlist public with it.
 */
data class PlaylistVisibilityQuestion(
    val shown: Boolean?,
    val policy: PlaylistWritePolicy,
    val reason: PlaylistVisibilityReason,
    val mayMakePrivate: Boolean,
    val changes: Int,
    val token: List<String>,
)

/** What a write of a playlist does about the visibility. */
internal sealed interface VisibilityDecision {
    /** Send the write; [public] is the value it names, null to leave the parameter out. */
    data class Send(val public: Boolean?) : VisibilityDecision
    /** Write nothing and ask the user. */
    data object Ask : VisibilityDecision
    /** A replacement under the choice "public": first make the playlist public by itself. */
    data object StepFirst : VisibilityDecision
    /** Nothing is left to write: the edit is done. */
    data object NothingToWrite : VisibilityDecision
}

/**
 * Whether a choice of the user has any part in the delivery of an edit. Where the visibility stays by itself
 * (policy KEEPS), an edit that names none leaves it as it is, with or without a choice: it is never asked about again.
 * A server that ignores the field is never asked about: its answer says nothing about the visibility.
 */
internal fun consentApplies(policy: PlaylistWritePolicy, named: Boolean?): Boolean = when (policy) {
    PlaylistWritePolicy.KEEPS_AND_IGNORES -> false
    PlaylistWritePolicy.KEEPS -> named != null
    else -> true
}

/**
 * The one decision for every write of a playlist edit. [replacement] says that the write replaces the whole song list
 * (`createPlaylist` with the playlist's id) and not an `updatePlaylist`; [content] that it carries a name or a change
 * of the songs; [fresh] is F, [named] W and [known] B.
 */
internal fun decidePlaylistWrite(
    replacement: Boolean,
    content: Boolean,
    policy: PlaylistWritePolicy,
    fresh: Boolean?,
    named: Boolean?,
    known: Boolean?,
    consent: PlaylistConsent?,
): VisibilityDecision {
    if (consent != null && consentApplies(policy, named)) {
        // An unknown F shows no change by another client only where the server never states the visibility. From a
        // server that has stated one since the choice was asked, it is news.
        val unchanged = if (fresh == null) consent.neverStated else fresh == consent.expected
        if (!unchanged) return VisibilityDecision.Ask
        val chosen = consent.chosen
        if (replacement) {
            return when {
                policy.keeps -> VisibilityDecision.Send(null)
                !chosen -> VisibilityDecision.Ask
                // An unknown F is here one that was never stated.
                fresh == true || (fresh == null && consent.own) -> VisibilityDecision.Send(null)
                else -> VisibilityDecision.StepFirst
            }
        }
        if (!content && fresh == chosen) return VisibilityDecision.NothingToWrite
        return VisibilityDecision.Send(chosen.takeUnless { policy.keeps && fresh == chosen })
    }
    // A replacement carries no `public`: an edit with W that replaces the list is a replacement like any other.
    if (named != null && !replacement) {
        if (fresh == named) {
            return if (content) VisibilityDecision.Send(named.takeUnless { policy.keeps })
            else VisibilityDecision.NothingToWrite
        }
        // Nextcloud Music ignores the field: there is nothing to ask about.
        if (policy == PlaylistWritePolicy.KEEPS_AND_IGNORES) return VisibilityDecision.Send(named)
        // Nobody changed it since the phone learnt it: the user's own change.
        return if (known != null && known == fresh) VisibilityDecision.Send(named) else VisibilityDecision.Ask
    }
    if (!content) return VisibilityDecision.NothingToWrite
    if (replacement) return if (policy.keeps) VisibilityDecision.Send(null) else VisibilityDecision.Ask
    return when {
        policy.keeps -> VisibilityDecision.Send(null)
        // A server whose behaviour is not established may set the visibility with any write: only a playlist that it
        // does not call public is written to unasked.
        policy == PlaylistWritePolicy.UNKNOWN && fresh != true -> VisibilityDecision.Send(null)
        // Ampache, named by the answer, and the playlist explicitly private: the update leaves it private.
        policy == PlaylistWritePolicy.SETS && fresh == false -> VisibilityDecision.Send(null)
        else -> VisibilityDecision.Ask
    }
}

/**
 * Whether an edit queued now will probably wait for the user, told from what the phone holds: the [policy] of the stored
 * type and the visibility it [known]. [replacement]: the edit writes the whole song list; [switch]: songs are added with
 * "Mark the playlist as public".
 */
internal fun playlistEditWillProbablyWait(replacement: Boolean, switch: Boolean, policy: PlaylistWritePolicy, known: Boolean?): Boolean =
    when {
        policy.keeps -> false
        replacement -> true
        policy.sets -> !switch && known != false
        else -> !switch && known == true
    }
