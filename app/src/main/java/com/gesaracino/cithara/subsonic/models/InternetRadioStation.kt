package com.gesaracino.cithara.subsonic.models

import android.os.Parcelable
import androidx.annotation.Keep
import kotlinx.parcelize.Parcelize
import com.google.gson.annotations.SerializedName

@Keep
@Parcelize
class InternetRadioStation @JvmOverloads constructor(
    var id: String? = null,
    var name: String? = null,
    var streamUrl: String? = null,
    @SerializedName("homePageUrl", alternate = ["homepageUrl"])
    var homePageUrl: String? = null,
    var coverArt: String? = null,
    var source: String? = null,
    var pendingState: String? = null,
    var pendingRevision: String? = null,
    var pendingKey: String? = null,
    var pendingCandidate: String? = null,
    var ownerServerId: String? = null,
    var ownerEpoch: Long? = null,
    /** Why a queued change is not delivered, one of [com.gesaracino.cithara.library.radio.RadioDeliveryReason]; null when there is no reason (yet). */
    var pendingReason: String? = null,
    /** What the queued change does: `create`, `update` or `delete`; null when there is no queued change. */
    var pendingAction: String? = null,
    /** The queued creation may have been dispatched to the server (its marker is true or absent, or its station was recorded): its write may have been applied. */
    var pendingSent: Boolean = false,
) : Parcelable
