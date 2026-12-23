package com.gesaracino.cithara.service

import com.gesaracino.cithara.library.server.SignedInAccount
import java.util.UUID

/**
 * Names one hand-over of the queue between players ([BaseMediaService.setPlayer]). It is the tag of every item that
 * hand-over loads. A Cast receiver is sent it with each item and repeats it, so an item of an earlier queue is known
 * whatever the order of the player's reports.
 *
 * It also holds the account its item was given for, in memory alone: equality and text are [value]'s, so the account
 * reaches no receiver and no log.
 */
class HandOverName(val value: String, val account: SignedInAccount? = null) {
    override fun equals(other: Any?) = other is HandOverName && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = value

    companion object {
        fun random(account: SignedInAccount? = null) = HandOverName(UUID.randomUUID().toString(), account)
    }
}
