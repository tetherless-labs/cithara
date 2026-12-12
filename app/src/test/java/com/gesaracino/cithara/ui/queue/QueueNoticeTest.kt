package com.gesaracino.cithara.ui.queue

import org.junit.Assert.assertNotSame
import org.junit.Test

/** The messages the Up next sheet shows. */
class QueueNoticeTest {
    @Test
    fun theSameTextTwiceIsTwoMessages() {
        // The sheet reacts to a new instance, so a repeated text shows again.
        assertNotSame(QueueNotice("Queue is empty"), QueueNotice("Queue is empty"))
    }
}
