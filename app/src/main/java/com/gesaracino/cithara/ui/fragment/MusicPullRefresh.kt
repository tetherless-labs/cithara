package com.gesaracino.cithara.ui.fragment

/** The times of a pull's spinner, which [com.gesaracino.cithara.viewmodel.PullController] keeps. */
object MusicPullRefresh {
    // From SwipeRefreshLayout 1.2.0 (verified in its bytecode): after the release the spinner
    // animates into place for 200 ms and only then calls onRefresh; setRefreshing(false) plays a
    // 150 ms scale-down. So the release is 200 ms before onRefresh, and a spinner that must be
    // gone 3 s after the release starts hiding at release + 3000 - 150 - FRAME_MARGIN_MILLIS.
    const val SETTLE_MILLIS = 200L
    const val HIDE_MILLIS = 150L
    const val CAP_MILLIS = 3_000L

    // Safety margin: the end of the settle animation (which calls onRefresh) and the hide
    // animation each land on the next display frame, so the real sequence runs a few tens of
    // milliseconds longer than 200 + 150. A run measured on an emulator took about 3.05 s
    // without this margin.
    const val FRAME_MARGIN_MILLIS = 150L
}
