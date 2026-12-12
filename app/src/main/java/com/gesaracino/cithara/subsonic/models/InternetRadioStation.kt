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
) : Parcelable
