package com.gesaracino.cithara.service

/** Gives a controller the page of a children list it asked for, or the whole list when it did not ask. */
object ChildrenPaging {
    fun <T> slice(items: List<T>, page: Int, pageSize: Int): List<T> {
        // Legacy Android Auto passes Int.MAX_VALUE (or less than 1) to mean "everything"
        if (pageSize !in 1 until Int.MAX_VALUE || page < 0) return items

        val start = page.toLong() * pageSize
        if (start >= items.size) return emptyList()
        val end = minOf(start + pageSize, items.size.toLong())
        return items.subList(start.toInt(), end.toInt())
    }
}
