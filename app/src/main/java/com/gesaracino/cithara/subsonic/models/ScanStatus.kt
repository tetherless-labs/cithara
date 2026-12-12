package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

@Keep
class ScanStatus {
    @SerializedName("scanning")
    var isScanning = false
    var count: Long? = null
    var lastScan: String? = null
    var folderCount: Long? = null
}
