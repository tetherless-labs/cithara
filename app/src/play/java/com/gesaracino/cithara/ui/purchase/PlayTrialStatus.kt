package com.gesaracino.cithara.ui.purchase

/** The local seven-day trial shown by the Play edition. */
internal data class PlayTrialStatus(
    val expired: Boolean,
    val days: Int = 0,
    val hours: Int = 0,
    val lessThanOneHour: Boolean = false,
) {
    companion object {
        const val DURATION_MILLIS = 7L * 24L * 60L * 60L * 1_000L
        private const val HOUR_MILLIS = 60L * 60L * 1_000L

        fun at(nowMillis: Long, firstInstallMillis: Long): PlayTrialStatus {
            val remaining = firstInstallMillis + DURATION_MILLIS - nowMillis
            if (remaining <= 0L) return PlayTrialStatus(expired = true)
            if (remaining < HOUR_MILLIS) {
                return PlayTrialStatus(expired = false, lessThanOneHour = true)
            }

            val totalHours = (remaining / HOUR_MILLIS).toInt()
            return PlayTrialStatus(
                expired = false,
                days = totalHours / 24,
                hours = totalHours % 24,
            )
        }
    }
}
