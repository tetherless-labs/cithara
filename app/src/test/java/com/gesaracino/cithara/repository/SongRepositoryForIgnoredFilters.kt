package com.gesaracino.cithara.repository

/**
 * A song repository told that the active server ignores the years and the genre of a random-songs request (LMS), for
 * tests of other packages: the constructor that takes the answer is visible to this package only.
 */
fun songRepositoryForAServerThatIgnoresTheFilters(): SongRepository = SongRepository { true }
