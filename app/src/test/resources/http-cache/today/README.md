# Stored lists as written by the HTTP client

A store of the app's HTTP cache, read back by `StoredListsFixtureTest` (specification BS-000-101). It lets a later
version of the HTTP client be compared with the store that this one wrote.

- Written on 2026-12-29 by `StoredListsFixtureTest.writeStore()` with Cithara 4.33.0, OkHttp 5.0.0-alpha.14,
  Okio 3.9.0 and Retrofit 2.11.0, on the JVM (Robolectric).
- Synthetic data only: the server address `http://music.example:4533` (a reserved domain), the test user `tester`,
  lists with one entry named `stored`, and two `Vary` headers. No sign-in data.
- `journal` and two files for each of the eight stored reads: `.0` the request address and the headers, `.1` the body.
- The test sets the two times of each entry (`OkHttp-Sent-Millis`, `OkHttp-Received-Millis`) to the time of its run,
  because the app shows a stored list for a limited time only.

Do not write these files again to make a test pass: they show what an earlier client left on a phone. A store of
another client version goes into a folder of its own, written by the same method: call it from a temporary test and
copy the files of the app's cache folder.
