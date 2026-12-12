# `getAlbumList2` `type=byYear` ignores the direction of the year range (gonic and Ampache)

Two separate reports: file the first part in the gonic tracker and the second in the Ampache tracker. Both use the same library and the same four requests:

- `getAlbumList2?type=byYear&fromYear=1900&toYear=2100&size=500`
- `getAlbumList2?type=byYear&fromYear=2100&toYear=1900&size=500`
- `getAlbumList2?type=byYear&fromYear=1990&toYear=2010&size=500`
- `getAlbumList2?type=byYear&fromYear=2010&toYear=1990&size=500`

The Subsonic API says that `byYear` lists albums in chronological order from `fromYear` to `toYear`, and in reverse chronological order when `fromYear` is greater than `toYear`. Navidrome 0.64.2, LMS 3.82.0 and Nextcloud Music 3.3.1 do this on the same library.

---

## Part 1, for gonic

Subsonic API: `getAlbumList2` `type=byYear` is always newest first, whatever the order of `fromYear` and `toYear`

### Environment
gonic v0.23.0, Docker image `sentriz/gonic:v0.23.0`.

### What happens
`fromYear=1900&toYear=2100` and `fromYear=2100&toYear=1900` return the same list in the same order, newest first (2025, 2021, 2020, 2017, ...); `fromYear=1990&toYear=2010` and `fromYear=2010&toYear=1990` likewise (2010, 2008, 2006, 2003, ...). An oldest-first list cannot be obtained.

### Expected
Oldest first when `fromYear` < `toYear`, newest first when `fromYear` > `toYear`.

### Likely cause
`server/ctrlsubsonic/handlers_by_tags.go`, lines 166 to 171 at tag v0.23.0; the project's own golden files `test_get_album_list_two_by_year` and `test_get_album_list_two_by_year_inverted` hold the same order, so the tests currently pin it.

---

## Part 2, for Ampache

Subsonic API: `getAlbumList2` `type=byYear` is ordered by album name, not by year

### Environment
Ampache 8.4.0, Docker image `ampache/ampache:8.4.0`.

### What happens
The year range filters the albums correctly, but the list is sorted alphabetically by album name, and the same list in the same order is returned whichever way round the range is given. Example, `fromYear=1990&toYear=2010` and `fromYear=2010&toYear=1990` both return: "Lone Single" (1996), "Long Road Home" (2010), "Loose Ends" (2006), "Midnight Mixtape" (1991), "Rainy Day Sampler" (1999), "Sparks & Embers" (2008), "Two Windows" (2003).

### Expected
Chronological order from `fromYear` to `toYear` (reverse chronological when `fromYear` > `toYear`).

### Likely cause
`src/Module/Database/Query/Search.php`, around lines 299 and 709 to 727 at tag 8.4.0: `byYear` is filtered on the original year, ordered by album name, and a reversed range is swapped instead of reversing the order.
