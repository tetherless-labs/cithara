package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep

@Keep
class Line {
    var start: Int? = null
    // Required by the specification, but a server may leave it out or send null (F-17): never assume it.
    var value: String? = null
}
