# Changelog

All notable user-visible changes to Cithara are documented here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added

- Podcast episodes can be downloaded to the phone from the episode menu. Downloaded episodes are listed in Downloads under their channel and play offline. Lightweight Music Server (LMS) refuses these downloads; with Nextcloud Music the phone must reach the podcast's own site.
- "Keep on this device" for a new radio station that the server did not take: the station is kept in your own stations on the phone and the waiting change is dropped.
- A like or unlike that the server refuses for good (for example, your account is not allowed to) stays in "Changes waiting to sync" as "Not accepted", with Retry and Discard. The heart goes back to what the server has, and the app stops sending it by itself.
- Podcast channels you add or remove show at once: a removed channel or episode disappears from the lists, and an added channel appears as "waiting to sync" until the server has it. They stay through refreshes and restarts.

### Changed

- On Ampache, which sets a playlist's visibility with every change, some edits now wait for your choice: any edit of a playlist that is public or not known to be private, every new order of songs, and removing the first song. On a server whose behaviour Cithara does not know, any edit of a public playlist and every new order of songs wait for your choice too. Open the playlist: both choices apply your changes. Choose "Apply and make private" or "Apply and make public" (only "public" when the whole song list must be saved again), or "Use server version", which discards the waiting changes. Once a playlist is private, renaming it, adding songs and removing songs other than the first need no further choice. Other users of the server may see a public playlist. Until you choose, the changes stay on the phone.
- "Mark the playlist as public" now says that other users may see the playlist. If the playlist was made private elsewhere and the phone did not know, the app asks before it makes it public.
- Pull to refresh asks the server for new content, also when the app had marked the server as unreachable. The spinner stops within 3 seconds, while a slow refresh goes on. What is saved on the phone stays.
- When a pull to refresh fails or is incomplete, one message says why, with "Try again" for only the part that failed. With nothing saved, the screen says it, with "Retry".
- You can now pull to refresh music folders and their subfolders, the podcast catalogue and podcast channel pages.
- Updated the Cithara app icon with a new kithara design. Libre uses the same design in green.
- Editing a server's address or user name now asks first when downloads or unsent changes are affected: the same library keeps them. With downloads, another library or account is saved as a new server.
- Changing a server's address from https to http now asks first, and says that waiting downloads will use the unencrypted connection.
- Editing the server you are using so that it means another account or library now stops playback and signs in again.
- Redirects of songs and downloads can no longer take your sign-in data to another server. If your server is saved as http and sends everything to https, songs do not play or download until you change its address to https.
- A play report whose result is unknown is no longer sent again, so in rare cases a play is missing on the server.
- The same song can be in the queue more than once, for example when you add an album that holds a queued song.
- Changes to the queue, also made while paused, are now sent to the server a few seconds later when queue sync is on. With LMS, which does not keep a saved queue in order, the app can then ask which queue to keep.
- In Android Auto, a song that fails offline shows the phone's sentence "You're offline. Couldn't play this song." instead of a technical "Source error".
- In Android Auto, a mix that can't start without a connection, from a list or from the player button, says "No connection" or that the server isn't answering. Tapping the instant-mix button again while a mix is on its way says "Generating instant mix...".
- In Android Auto, messages call the server "the server" when its name is its address or contains one, instead of showing the address.
- In Android Auto, an offline search with nothing downloaded that matches says "You're offline. Nothing saved matches.", a voice request that finds nothing says "No results for “…”", and the sign-in message asks you to use the phone only when it's safe.
- Offline, podcast episodes that are not on the phone are dimmed, like songs that are not on the phone.
- Links to songs and playlists you saved open offline, and a link no longer contacts the server while the app is offline.
- Continue listening no longer contacts the server while the app is offline, and pulling down to refresh Home refreshes it along with the rest.
- A song that can't be reached now stops sooner. A song that is starting fails after about 8 seconds without an answer from the server, and a song that was playing and got interrupted fails after about 12 seconds. Before, the app kept retrying for up to two and a half minutes. A slow stream that keeps delivering is not stopped.
- Offline, a song that isn't on the phone stops at once. The player no longer skips to the next stored song, and a list no longer starts at another song.
- When a song fails, a message says so ("You're offline. Couldn't play this song." or "Couldn't play this song." with the reason) and offers Retry. The notification says "Playback stopped: this song isn't available offline." Playback does not start again by itself when the network returns: use Play or Retry. Retry and Play check the server first when it was unreachable.
- If the failing song is also stored on the phone, that copy plays.
- Android Auto without a connection now shows Recently played, Most played, Recently added, Genres and Radio from what the phone saved, and a genre lists its downloaded songs. These lists also stand in when the server doesn't answer, and Radio always lists the stations you added on the phone.
- In Android Auto, a mix started without a connection is refused at once, without contacting the server, and what was playing goes on.
- Android Auto without a connection now lists the podcast episodes downloaded to the phone, newest first, and shows the folders already opened on the phone or in the car. Songs in folders show whether they are on the phone. The downloaded episodes also stand in when the server doesn't answer.
- Waiting radio changes now say what is wrong: the server does not support it, you are not allowed, you need to sign in, the server has a problem and the app will try again, or the change is waiting to sync. A change that was never sent is never described as refused by the server.
- Pulling down to refresh the Radio tab tries again, even when the server did not answer well before, and sends the waiting radio changes as soon as the list loads.
- When the server's radio stations can't be loaded, the Radio tab shows the stations saved on the phone with a calm notice instead of "Couldn't update". Pull down to refresh the station list; each visit to the tab also tries again until the stations have loaded. Previously saved stations remain available if the update fails.
- In Android Auto, the radio list shows the stations saved on the phone, or an empty list, instead of an error when the server's radio fails.
- Playback now uses the Media3 1.11.1 library.
- Changes are saved at once, even while the server is slow to answer another change: likes, ratings, bookmarks, radio stations, playlists, shares, podcasts and the play queue. Closing the app right after a change no longer loses it.
- Editing or deleting a server no longer waits for an upload that is still going on.
- Resume positions are saved at once, without waiting for the server's bookmarks.
- A playlist visibility change that the server refuses is no longer shown as the playlist's visibility, and a later rename does not send it again. It stays in the waiting changes as "Not accepted".
- Retry and Discard on a playlist change that is being sent answer at once, instead of waiting for the server.
- When the server returns HTTP 403 without a specific Subsonic error code, a like or unlike shows as "Not accepted". The same response to a request to create a radio station shows as "Not confirmed".
- A bookmark deletion that the server refuses shows the bookmark again.
- A change that the server answers with error 60 (trial over) shows as "Not accepted", for likes and radio changes too.
- A podcast change that the server refuses says "The server refused the change".
- A refused playlist rename no longer shows as the playlist's name: the last confirmed name is shown, and Retry makes the rename effective again.
- A change to a playlist that was deleted on the server is marked as such, and you can discard it.
- The podcast "waiting to sync" label is translated.

### Fixed

- When two updates of your radio stations or of a playlist overlap, the older answer no longer replaces the newer list, on screen or in what is saved for offline use.
- One unclear answer of the server no longer switches off podcasts, shares or the library scan. The app says "not supported" only when the server's version or documentation says so.
- When the server sends no podcast or share list, the app says so and offers Retry, instead of showing an empty list.
- More changes whose result is unknown now show as "Not confirmed" instead of "Not accepted". This includes a change to the queue or to a radio station when the server then refuses the app's next check.
- A "not found" answer alone no longer counts as proof that a share, podcast channel or episode was removed. The app then also looks at the server's current list.
- Before the app repeats a share edit whose result is unknown, it compares the edit with the share on the server and leaves the decision to you if they don't fit. A first attempt is not compared, and a change made on another device just after the check can still be overwritten.
- An individual song download that receives HTTP 403 without a specific Subsonic error code stays in the list as failed, and the app no longer asks you to sign in again.
- What the app knows about your server now survives a failed connection. If the app could not ask the server since it started, it asks again when the server is back.
- A waiting download now always uses the sign-in of its own server and account.
- A play now waits while the server is down behind a gateway, and is not counted twice after a gateway error.
- A new playlist is no longer created twice when a gateway in front of the server reports an error.
- The app no longer crashes when casting ends and the Cast device reports only part of the queue.
- When casting ends, your own queue returns around the song that is playing, if the app can verify that song.
- Removing, moving, clearing or shuffling songs on the queue screen no longer acts on another song when the screen and the player differ.
- Editing the queue while paused no longer moves your place in it to another song.
- A play queue saved at the start of a song is no longer reported as a conflict when the server leaves out the position.
- "Undo" after switching accounts no longer puts the other account's songs into the saved queue.
- The remote control over the local network no longer loads or changes the queue after the user name of its server was edited.
- After you switch server or account, anything still on its way for the old one, such as a mix or a saved queue, no longer changes your queue.
- In Android Auto, a list or a mix from a server or account you switched away from no longer plays.
- In Android Auto, tapping a song now uses the newest list that contains it.
- A finished item no longer comes back in Continue listening after its bookmark is deleted, or when the app is closed right after you clear its resume position.
- "Keep on this device" is no longer offered for a radio station that the server may already have created.
- After an update from 4.33.0, a new radio station that was waiting for sign-in is no longer created again without asking: the app looks for it in the server's list. If it is not there, it stays as "Not confirmed" until you discard it.
- The radio editor's Save and a rating are released when you switch server while they wait, instead of staying busy.
- Loading the play queue right after switching server no longer loads the old server's queue.
- Opening a playlist while changes to its tracks are waiting no longer briefly shows it empty.
- A stale position no longer overwrites or clears the resume point after Cast or UPnP, and a finished item stays finished after a hand-back to the phone.
- Plays, history and resume positions are kept on Cast also when the app has to read the queue back from the Cast device, for example after the app was closed or when a new queue repeats songs.
- After you switch server or account, what a Cast device still plays from the other account is no longer recorded for the new one.
- Switching between Cast and a UPnP renderer keeps the queue, and leaving the old one no longer moves playback to the phone.
- A rating changed on the phone is no longer overwritten by an older answer from the server.
- A podcast channel is not added twice after a gateway timeout.
- Saved albums, artists, radio stations and artist notes no longer disappear after an incomplete answer from the server.
- A list from the server with some entries the app cannot identify no longer removes saved albums, artists, songs or likes from your library.
- Large libraries are now complete when the server, or a proxy in front of it, returns fewer albums per page than asked.
- Offline, the Radio tab keeps the newest saved stations instead of an older copy.
- A waiting radio change is no longer marked done or in conflict because of an incomplete station list.
- The podcast and share lists you load with pull to refresh or Retry are now the ones the app shows offline afterwards, if your server allows answers to be stored and the app's small cache still holds them.
- Podcast, share and folder lists could be missing offline although they had loaded before, because parts of the app could remove each other's stored answers. The app no longer does that. A list can still be missing, for example if your server does not allow storing it, or if the app's small cache or the system has removed it.
- A pull to refresh, and a new Discovery pick, no longer take an older answer stored on the phone for the server's; a library update no longer fails because of one.
- A failed pull to refresh of the shares on Home, or of the music folders in Library, no longer replaces the saved list with the error.
- A request to download a podcast episode on the server is no longer reported as sent from an answer stored on the phone.

### Removed

- The red error card in the player and the red error line in the mini player. "Still trying to reach the server…" is gone too.

### Fixed

- Renaming a playlist, adding or removing songs, Retry, and changes that waited offline no longer make public a playlist that was made private elsewhere. On Navidrome, Gonic and Lightweight Music Server (LMS) they leave the visibility as it is; Nextcloud Music ignores it.
- The app no longer closes at every start after a sign-in was interrupted. It shows the sign-in screen; saved servers, downloads and waiting changes stay.
- On a server where another app saved a bookmark at the very start of a song or episode, Continue listening, resume positions and bookmark removals sync again. Such a bookmark is not shown as a place to resume.
- Songs, downloads and covers play and load from a server whose address starts with "rest" (for example `rest.example.org`).
- In the Libre version, a song that another app (a car or a voice assistant) adds to the queue without artist information no longer shows a technical address in place of the artist.
- On LMS, a decade's song list shows only songs of those years, and the Android Auto genre shuffle plays only songs of that genre. LMS ignores those filters, so the app now applies them itself; a decade's list can therefore be shorter than the decade's songs, or empty.
- After you play another song from an album, playlist, artist, search or song list page, only that song shows the pause icon; the song that played before no longer keeps it.
- Up next no longer bounces up and down when you scroll a short queue quickly: a fast scroll that reaches the top or the end of the list stops there, and dragging the list down from the top still closes it.
- In Android Auto, a mix whose request fails no longer stops what was playing.
- In Android Auto, the "For you" mixes, such as Quick mix, no longer fail when the album they pick, or the server's random pick, has no songs.
- Deleting a radio station now says "Radio station deleted" instead of "Radio station updated", and a deletion waiting for the server says so.
- In Android Auto, the player shows the Cithara icon next to the back arrow instead of a generic equalizer icon.
- A radio station saved on a server that is known not to support internet radio is refused at once and nothing is saved. Otherwise the change waits and says why, instead of waiting for ever without a word.
- A radio change is no longer refused because the server, or a proxy in front of it, gave an unclear answer. The change waits, shows why, and is sent when the server answers normally.
- Tapping Save twice quickly in the radio station dialog no longer adds the station twice.
- Album and artist favourites no longer flip back after a refresh. A favourite changed on another device shows after the next favourites refresh or the next refresh of that album or artist page.
- A deleted or edited radio station no longer comes back for a moment when the station list loads.

### Known issues

- The server protocol cannot make a change depend on what the server holds. A change of a playlist's visibility made elsewhere at the very moment the app writes can be overwritten. On Ampache, a private playlist that another device makes public at that moment is private again.
- If the server behind an address has become an Ampache since the app last learnt what it is, a plain rename can make a public playlist private. It never makes a private playlist public.

## [4.33.0] - 2026-12-12


This is the first Cithara release. It is a separately installable application with its own package names, visual identity, links, network discovery name, backup format, store metadata, and release pipeline.

### Removed

- The server's local address setting. Cithara now connects to a server only through its address; a local address you had set is removed when the app updates, and server backups no longer include it (older backups still import).

### Fixed

- Every setting does what its text says, and no setting can break the app:
  - A very large "Server response wait" (formerly "Ping timeout") no longer makes the app crash at every start. The row takes 1–60 seconds and explains what it does. An Android Auto first tab from an old Tempus backup no longer crashes Settings › Android Auto or Settings search. Malformed stored or imported values fall back to their defaults.
  - Editing the server you are signed in to, or signing in to it again, applies the new password and sign-in method at once. The server form no longer returns the typed password to the screen that opened it, and other apps can't open it.
  - Rounded covers use one default and change on the next screen. Covers stay visible offline after a cover-size change. Theme and Language rows show the current choice. On Android 7–11 the theme editor no longer offers color choices that do nothing, and on Android 12 or later tapping a color turns dynamic color off.
  - Hiding the bottom bar in portrait keeps the side menu reachable through a menu button, and the player chips no longer show under the mini player.
  - The streaming cache: after "Disabled", choosing a size caches songs again; opening the page no longer affects the cache; a new size applies at the next start, as the row says; and "Disabled" asks first. Re-picking the download folder in use no longer deletes the downloads; picking another folder asks first, with the number of songs.
  - Starred sync downloads a song, album or artist however it is starred, including from the album page, the notification, the car, and offline once the server confirms the star. Back or a tap outside the warning leaves the switch off.
  - A music library removed on the server is cleared at start or on a Library pull, and the toolbar never shows a raw id.
  - Skip silence works on podcast episodes. The pitch switch is now "Change pitch with speed", which is what it did. Radio stations play at normal speed and pitch, and continuous play no longer starts after a station or an episode. The speed set from a remote player on your network is kept.
  - Adding songs that are already in a playlist says "Already in …" or "Added N of M", also for a playlist you never opened.
  - "5 minutes" song preload is 5 minutes (it was 10). Sign-out keeps playback speed, skip silence, Data saver and the starred sync switches. Turning queue sync off stops pending queue saves and the conflict prompt.
  - Restoring a backup asks first, stops playback and restarts Cithara with the settings applied. It now restores the equalizer data too, and the page lists what a backup leaves out. Header values that are passwords or tokens are left out of backups.
  - Scan library reports the result ("Scan finished: N songs", "Only an administrator can scan this server", "Scan requested").
  - The minimum rating applies to every mix and shuffle, including the artist page, Downloads, menus, the instant mix, continuous play and Android Auto. Plain lists are not filtered.
  - The system equalizer is found on Android 11 or later. Without one, the row says so. Equalizer levels outside the device's range are clamped.
  - Search finds rows that are hidden until another setting is on and says what shows them. It also finds "Server response wait" by "timeout" or "ping".
  - Languages: Turkish and Polish ReplayGain choices apply, and German offers the parametric equalizer. On Android 7–12, the chosen language also reaches the notification, the car, the widget, downloads and other messages, and a change applies at once. The Home layout dialog shows section names in the current language. Italian uses "brani".
  - Placeholder controls that did nothing (automatic backup, backup folder) are removed.
- The settings in Settings › Home & lists do what they say:
  - "Show album year" shows or hides the year of every album on the artist page, not only of the albums it appears on, and no longer shows "(0)" for an album without a year. The album page always shows the year, and the setting's text now says so.
  - With "Sort recent searches chronologically" off, recent searches are sorted from A to Z, ignoring capitals (they were Z to A).
  - With "Show music directories" off, a Library pull no longer loads the folders, so it can no longer say "Couldn't refresh" because of the hidden section.
  - "Show item rating" also hides the heart in the queue. Song rows show the rating saved on the phone, including one waiting to be sent, as soon as you rate a song, and a rating of 0 shows no stars.
  - The player's star bar ("Show song star rating") shows only for songs. Tapping it while a radio station or a podcast played could rate the song played before. A change of the setting applies from the next song, with no restart.
  - "Show audio quality" shows sample rates such as 16/44.1 instead of 16/44.
  - "Playlist sorting" offers all eight orders in Spanish and Catalan too.
- A song saved to your chosen download folder together with others could be treated as not downloaded and skipped offline; each saved song is now kept.
- Folders and other server-only lists (music folders and their contents, shares, podcasts, similar songs) show what was loaded before whether the phone is offline or only the server is away; before, a server that was down showed "nothing is saved" where airplane mode showed the saved list. The first open after a start, before the app knows the server is down, still asks the server once.
- A refused rating is reported once, naming the song, album or artist ("Couldn't save the rating of …: the server refused it."), wherever you are, also when the page is closed, and not again after a rotation or a restart; a zero rating on a server that can't clear ratings says so in the same message ("This server can't clear the rating of …."); both fit the two lines of the message bar
- A play-queue conflict is announced with Review, wherever you are, and the first sync no longer reports a conflict: with no earlier sync to compare with, the server's queue is taken as the starting point and the phone's queue replaces it
- The count of unsent changes in the sign-out, server edit and delete confirmations no longer includes the phone's bookkeeping rows, and counts a song liked several times once
- A server address that redirects no longer turns waiting changes into refusals: a rating, a like, a play or a playlist edit stays waiting, and the offline sheet says where the address redirects to (scheme, host and a non-default port) and offers "Edit server", which opens with that address filled in and keeps the waiting changes and your saved listening positions when you save it (so does changing only http to https). The explanation stays until a change is delivered or you edit the server. A proxy's gateway error (HTTP 502, 503 or 504 without a server answer) is retried for every change, also when it lasts longer than a few minutes: the app tries again for about 45 minutes, and "Try again", a pull-to-refresh that the server answers, the next start, or any request that gets an answer again after the gateway error (at most once per 5 minutes) send what is left.
- Plays are no longer lost when the server's answer was unclear: a play whose outcome was uncertain is sent once more an hour after it was queued, even if the connection comes back sooner, with its original time (a small risk of a duplicate play is accepted), and plays queued by older versions are sent once.
- Changes are sent as soon as the server is back: when the connection returns, changes that were waiting out a retry delay (a rating, a bookmark, a play, a playlist edit) are sent at once instead of after up to 15 minutes, likes are sent without waiting for the system, a like no longer gives up for the rest of the session after failures during an outage, and queued changes no longer pile up one background job per change.
- Android Auto works offline: with no network, or the server not answering, Albums, Artists, Playlists, the starred lists and the tracks of an album or playlist show what the phone saved of the active server instead of one message row, and nothing waits for the server to time out. Songs show whether they are downloaded, and the car's search and voice commands find downloaded songs. Downloads stay available, and a list with nothing saved still shows the row that opens them.
- A playlist you delete disappears at once from the Library, Playlists, Home and the playlist chooser, and its page closes. Offline, or while the server can't take the change, the message has Undo; online the deletion is sent at once and says “Playlist deleted”. A playlist deleted on the server while you had changes waiting says so and offers "Discard changes" (or "Use server version") instead of an unexplained warning.
- A share you revoke or a podcast channel or episode you remove that is already gone on the server now counts as done, instead of a warning that never goes away.
- A change the server refused, or that waited for sign-in (a share, a podcast, a channel or an episode), can be retried by doing it again. A conflicting radio station edit, or a station change the server refused, has "Discard my edit" and the station shows the server's version again. Refusal messages are no longer shown again on every visit.
- Searching again no longer closes the app.
- Downloaded songs show on album, artist, genre and year pages offline: an album never opened online lists the songs of it saved on the phone ("N of M songs saved"), an artist page lists its saved albums, genre, genre filter and decade lists show the downloaded songs that match, the artist's "Show all songs" shows the saved top songs, and a Home "Show all" list says it is showing the albums saved on the phone, instead of "nothing is saved". With nothing on the phone the offline text stays.
- Lists known to be empty no longer say nothing is saved: starred tracks, albums and artists, Made for you, Best of, the album lists and the catalogues show "No content" offline when their last answer was empty; whole screens show "Loading…" while they wait, and the starred artists list can be pulled to refresh and reloads by itself when the network returns.
- Pull to refresh works and reports its result on every screen: Home, Library, Albums, Artists, Genres, Playlists, the Radio tab and the album lists ("Show all") keep the spinner until the refresh ends, ask the server (after a check when it was marked unreachable), and say "You're offline" or "Couldn't refresh" once; the album lists can now be pulled.
- The offline sheet and chip now tell the current cause and keep up with it: the sheet updates while open (and closes when the app is back online), names an address that can't be found, a certificate that isn't trusted, or a server error (HTTP 5xx, with a "Server problem" chip that doesn't count as offline), says whether the network has no internet or needs a sign-in, and shows when the library was last updated after a restart. The chip puts the state first ("Offline · name"), so a long server name can't cut it off, and appears only after 1.5 seconds so a short interruption doesn't make it flicker.
- Item actions that need the server say why they can't run offline. With the server unreachable, album, artist and playlist actions use the saved songs at once instead of waiting for the server.
- Signing in, the server form and the server list now say what is wrong: a phone with no network, an address that can't be found, a refused connection, no answer in time, or a secure connection that failed (a wrong `https://`, an untrusted certificate), each with what to check. A failed sign-in from the list no longer shows raw error text. The password field no longer keeps "Wrong username or password" after a later test or an edit of the address or user name. With no network the list shows one "You're offline" line instead of "Can't reach it" on every server, and checks the servers again by itself when the network returns.
- The Podcast tab no longer says there are no podcasts when it could not load: it says "Loading…", the offline text, or "Couldn't update", and offers "No podcasts yet" and Hide tab only when the server answered with no channel (or has no podcasts). It reloads by itself when the network returns and can be pulled to refresh with one result message. The channel catalogue and a channel's page show the same states and the offline chip. Asking the server to download an episode now says "Your request has been sent to the server" only after it answered, and says why when offline or failed.
- On a server without sharing, Home's Shared section shows "No content" and pulling Home no longer says "Couldn't refresh".
- Lyrics follow the app's offline state: they are asked for on a LAN-only Wi-Fi too, say "Lyrics aren't saved for offline use" offline when not saved, "Couldn't load the lyrics" when the request fails, and "No lyrics available" only when the server has none; they load by themselves when the network returns. The player no longer asks the server for the album and artist of every song it does not show.
- Folder browsing shows why a folder is empty: a folder that can't be read says "Loading…", the offline text or "Couldn't update" instead of a blank page, shows the offline chip, keeps the parent folder when you go back, and reloads by itself when the network returns. Play folder and Download folder say so offline instead of doing nothing, and Play folder starts with the songs it could read and says "Some folders couldn't be read".
- Sharing, the playlist track editor, Settings Scan library and music library, Load queue and the radio directory search now say what went wrong: offline, failed, or not supported by the server. A share is never taken from a saved answer; a playlist never opened online says to open it once online instead of opening empty; the scan shows no raw error text; Music library keeps the folder name when the list cannot load and asks again on reconnect; the radio directory shows its message in its popup and no longer pops a toast.
- One slow request no longer turns the whole app offline: the server is marked unreachable only when a connection fails or a check of the server itself gets no answer, and a request that fails while the phone has no network no longer leaves the app offline after the network returns.
- The app leaves offline mode by itself when the network returns: when the phone gets a network, or switches to another one, while the server is marked unreachable, it checks the server once. "Try again" now waits up to 12 seconds, and the start-up check of the local address no longer flashes "Offline" before the app switches to the public address. The "Server ping timeout" setting now says what the app does (x2 up to 10 seconds).
- Signing out, or switching to another server from the offline sheet, now asks first when the app is offline, the server has a problem or needs you to sign in again, or changes made on the phone have not been sent yet, and says what is kept or cleared. The sheet no longer offers the switch while the phone has no network, so a tap cannot lock you out.
- Saving a server with a new address or username, or deleting a server, now names the unsent changes it would discard and asks before doing it. The delete dialog and the server menu now say that a server's downloads are deleted with it.
- The Artists "See all" screen in Library no longer closes the app when it opens.
- The app no longer closes when the screen is torn down (closed or rotated) while a song row is still animating, for example right after a like.
- Songs downloaded after they were queued play offline: the queue gives them the address of their copy on the phone when the download completes or the app goes offline (the song that is playing is never touched), and a song cached in another quality also plays when the server is unreachable while the phone has a network.
- Queues started offline begin at a song that can play: Play and Shuffle keep the whole list but start at the first song on the phone (the song you tapped when it is there), and the songs that cannot play offline are dimmed, and described as "Not available offline", in Up next and on the album page. Continue listening shows "Loading…" at once. Offline it reads the saved tracks. Online, if the server has not answered within two seconds, it starts the song at its position when the phone has it, or says that the server isn't answering yet and keeps waiting for it, without ever cutting the request short: other tracks of the album start from their beginning only when the app knows the server is away or the request fails, and a failure with nothing on the phone shows the offline message. An answer that arrives after you started something else is ignored. The notification and car instant-mix button no longer empties the queue when it cannot fetch a mix: it replaces the upcoming songs only when the mix arrives, and offline it leaves the queue and says you are offline. Continuous play is skipped offline and no longer stays stuck after a failed request.
- Continue Listening now updates as playback progress is saved or an item is completed.
- Favourite controls now follow refreshed album, artist, and song state after a confirmed change, while queued changes remain visible. The playback queue and media notification follow saved song favourites; queue ratings follow saved and pending edits.
- Ratings stay visible offline: the Rate dialog and the player show the rating saved on the phone, including one still waiting to be sent, and a refused rating shows the last confirmed value.
- Downloads, lyrics and the saved play queue now belong to the server they came from, so servers no longer show each other's items. Deleting a saved server deletes its downloads; changing its address or username keeps them.
- Adding a Home album to a playlist now shows loading or failure feedback and opens the chooser when its tracks are ready.
- Lists keep their place and a random order across refreshes and returns: an album's tracks stay where you scrolled them when the page refreshes or the network returns, Home's rows keep their scroll position when new data arrives, the Home playlist row no longer reloads on every return, and the Albums, Artists and Genres lists keep the Random order until you pick Random again.
- With a server's local address in use, the app now goes back online when the server answers again, and changing networks while music plays no longer leaves it offline.
- Offline playback skips songs that are not on the phone: when a song cannot play offline the player moves on to the next one that can and says so in the notification, or stops once with "Playback stopped: the next songs aren't available offline." ("this song isn't available offline" with repeat-one) instead of retrying with no network. A server that answers 502, 503 or 504 reads "The server stopped responding." and is retried, a failure with the server already known to be down shows at once, a slow load says "Still trying to reach the server…" after about 10 seconds, and a restored queue shows no error before you press Play.
- Failed downloads wait and resume: a download that fails because the server is briefly away stays in the Downloads screen's Waiting group as "Couldn't download · will retry", is sent again by itself, at once when the connection returns and otherwise by a few attempts over about fifteen minutes that ask the server first, and "Retry failed downloads" sends it on request. A song the server refused (missing, not allowed) is still dropped, but one refused because the password was no longer accepted waits and is sent again once you have signed in, together with the songs queued behind it. A failed song is never listed as downloaded or played from the phone.
- Downloads run on a Wi-Fi without internet when the server answers (a home network during an outage): they no longer wait for the system to confirm internet access. "Download only on Wi-Fi" still holds. The download texts say what is awaited: "when you're back online" only with no network, "when the server is reachable" when only the server is away, or "once you've signed in again".
- Downloaded songs show their cover offline: when a download completes the player-size cover of the song and of its album is kept (not with data saving on), the player falls back to the album's cover, and the artist page shows its picture offline without waiting for the artist information.
- "Download" on an album or an artist works offline from what is saved: the sheet no longer asks the server when it opens offline, the saved songs are queued at once and wait, and with nothing saved it says so instead of doing nothing. Online, when the server has not answered within 2 seconds, Download queues the saved songs, or says the server isn't answering yet and queues its answer when it comes.
- Downloads started offline say they wait, and are listed: a download with no network says "N songs queued. They'll download when you're back online." (or "…when you're on Wi-Fi." with Download only on Wi-Fi), the Downloads screen shows a "Waiting" group with the queued songs, and the notification says "Waiting for network" or "Waiting for Wi-Fi". Turning "Download only on Wi-Fi" off no longer lets queued downloads start at once and fail, and Home's download row no longer asks about mobile data when there is no network.

### Added

- Open a saved server offline: when signing in from the server list fails because the phone has no network or the server does not answer, and the server has its password stored and a library saved on the phone, the message offers "Open offline". It opens the app on what is saved (Home, the library, downloads), without sending anything; the password is checked when the server answers, and a refusal then shows "Sign in needed". A server with no saved library offers nothing, and "Switch to another server" still signs out (with its confirmation).
- A list of changes waiting to sync, with Retry and Discard: "Changes waiting to sync (N)" appears in the offline sheet and on the account card of Settings while changes made on this phone (ratings, likes, plays, playlist, share, podcast and radio station changes, bookmarks, the play queue) have not reached the server. It opens a list with each change's kind, the item's name where the phone knows it, and where it stands (Waiting, Needs sign-in, Not accepted by the server, Not confirmed, Conflict). Retry is offered for a stuck change that can safely be sent again, and Discard drops any change and puts back what it showed (the confirmed stars, the old playlist name, the unliked or liked heart).
- Offline search over saved music and downloads: with no connection, Search finds the saved albums and artists, the saved playlists and the songs downloaded from the active server (by title, album or artist), says "You're offline. Showing what's saved on this phone.", plays those saved songs, albums and artists with no request to the server, names the cause when nothing saved matches (no network, or the server not answering), and runs the search again by itself when the network returns. A server error while online now says "Couldn't search. Try again." with a Retry button instead of blaming the connection.
- The offline indicator on every screen that depends on the server: the album, artist and playlist pages, the album and song lists, the Albums, Artists, Genres and Playlists catalogues and Search show the same chip as Home ("Offline · name", "Server problem", "Sign in needed") and a tap opens the details. The toolbar comes back into view when the status changes. Screen readers hear "Offline", "Server problem" and "Sign in needed" once per change, and "Back online" when the connection returns (not when you switch server).
- A sign-in-needed state: when the server refuses the saved username and password the app says so ("Sign in needed" chip, and a sheet with "Sign in again" that opens the server form at the password) instead of showing failures, and is not treated as offline. Likes, ratings, shares, radio, podcasts and playlist changes made meanwhile say they wait for sign-in, and changes paused for sign-in are sent by themselves once the server accepts the account again or the app restarts.
- Playlist and genre lists now share server-scoped saved catalogues across Home, Library, full lists, playlist selection, and genre filtering. Each uses the same 12-hour freshness policy with its own sync key. Pulls request an update, and accepted playlist changes reconcile the saved list.
- A new Cithara identity with a gradient lyre icon, matching launcher, splash, toolbar, notification, widget, and store artwork.
- Three editions: Full (`com.gesaracino.cithara`), Libre (`com.gesaracino.cithara.libre`), and Play (`com.gesaracino.cithara.play`).
- A redesigned first-run and server-management flow with connection tests, server status, duplicate/edit/delete actions, home and away addresses, client certificates, custom HTTP headers, and sign-in guidance for different server families.
- Offline-first albums, artists, songs, favourites, playlists, genres, artist information, album notes, radio stations, discovery lists, and play history, isolated per server in Room.
- Background library refresh with freshness policies, single-flight synchronisation, reconnect revalidation, and safe multi-page catalogue updates.
- Durable server-scoped delivery for ratings, resume positions, completed-item bookmark deletions, share metadata edits, share revocations, radio station changes, and podcast subscriptions and removals, alongside likes and completed plays. Pending ratings, share edits, share revocations, and podcast changes report their delivery state.
- Saved Home sections for recent, frequent, newly added, and current-year releases, plus Discovery, Flashback, Continue listening, Made for you, and a real top-songs ranking for the last 7, 30, or 365 days.
- Pull-to-refresh and consistent saved-data states across Home, Library, catalogue screens, album, artist, genre, playlist, radio, and song-list pages.
- A redesigned player with Up next, queue undo, lyrics, sleep timer, Instant Mix feedback, playback failure states, and direct album/artist navigation. Playback queue snapshots can wait for delivery, and conflicting server queues are surfaced for a choice.
- Synced lyrics selection with offset support, plain-lyrics fallback, and tolerant parsing of malformed lines.
- ReplayGain modes, pre-amplification, clipping prevention, server-aware transcoding formats, streaming cache location and size controls, and upcoming-track pre-caching.
- Internal and external-directory downloads with Wi-Fi constraints, background retries, starred-download support, and visible fast scrolling.
- Settings split into focused pages with search, clearer descriptions, immediate theme updates, dynamic colour, configurable cover sizes, and complete Italian localisation.
- Every language in the language list is complete. German, French, Spanish (Spain and Latin America), Catalan, Basque, Portuguese (Brazil), Russian, Polish, Turkish, Azerbaijani, Swedish, Romanian, Japanese, Korean and Chinese (Simplified and Traditional) now translate every screen, setting, message and notification, as English and Italian do, and none is marked "(partial)". Outdated translations in these languages are corrected, for example favourite buttons whose description said the opposite, "Remove download" that said only "Remove", and "Pin to Home" that said "Add to favourites".
- Settings backup and restore, including saved server definitions without passwords, client certificates, or credential-like HTTP headers.
- A single offline indicator and details sheet that distinguishes a missing network from an unreachable server and offers retry or server switching.
- Android Auto improvements including configurable tabs, offline downloads, paging, clearer browse errors, voice routes for playlists/genres/titles/artists/albums, safer queue handling, and consistent grouping.
- Subsonic 1.16.1 and OpenSubsonic capability profiles, per-server workarounds, operation/version checks, token-to-password sign-in negotiation, encoded media URLs, response classification, and guarded media delivery.
- Automated contract fixtures and integration suites for Navidrome, Gonic, LMS, Ampache, and Nextcloud Music, plus JVM, Robolectric, device, migration, scenario, accessibility, and opt-in performance tests.
- CI for pull requests and the main branches, weekly real-server integration runs, and signed draft releases built in a separate private release repository from version tags.
- An About page with the exact version and edition, GNU GPL v3.0 license, source and privacy links, and the required Tempus and Tempo upstream credits.
- A Play-only seven-day free trial and Google Play one-time purchase, including pending and restored purchase states. When the trial ends, playback and new downloads are locked until the purchase; the library, settings, backups and sign-out stay available. A play started from the notification, a headset, the widget or the car while locked shows the reason in a notification. Full and Libre have no trial.

### Changed

- No "Back online" message bar when the connection returns: the offline chip disappearing says it, so a short network gap (for example Wi-Fi to mobile data) no longer shows a message. Screen readers still hear "Back online".
- Pull to refresh while the server is unreachable checks the server for up to 1.5 seconds instead of waiting up to 12. If the server is back, the screen refreshes as usual, with no "You're offline" message. If not, it says you're offline (at once when the server refuses the connection) and refreshes the screen by itself when the server answers later. The album, artist, playlist and song list pages do the same (they used to wait about 20 seconds).
- On Home's Music tab, pull to refresh no longer spins through an outage. If the app goes offline while the refresh runs, the spinner stops at once and "You're offline. Showing what's saved on this phone." shows once, without waiting for the offline chip. The saved sections stay, and the requests still running finish in the background with no second message. When the server is already unreachable, the spinner is gone within 3 seconds of letting go, and the check of the server waits up to that time. If the server answers later, Home refreshes by itself; if it answers in time, the refresh runs as usual.
- The offline chip sits in the top bar under the title, as on Home, on the Albums, Artists, Genres, Playlists and Podcasts lists, the album and song lists, the music folders and the podcast channel page; with a search field open it sits under the field, at full width. On the album and playlist pages it takes the empty title row next to Back while the page is at its top, and moves under the name once the name is in the bar. Online the screens look as before.
- On the artist page the offline chip no longer cuts the artist's name short: with the header open it sits beside Back, and once the header has collapsed it sits under the name.
- The mobile-data notice at launch says what it means and shows once: "You're not on Wi-Fi. Streaming will use mobile data." with one OK button, only on a mobile network, and not again after a rotation. The setting is now called "Mobile data notice" ("At launch, say when streaming will use mobile data."): it no longer promises a confirmation, since nothing asks and nothing blocks streaming.
- Playlists can be created and changed offline: Add to playlist, New playlist and Up next → Save to playlist are saved on the phone and sent when the server is back, like rename, edit, remove and delete, instead of saying playlists work only online. Online, an add says "Added to <playlist>" with View, and a new, saved or deleted playlist says so; a like or a rating online says nothing, since the heart or the stars already show it.
- Playlist, queue, and radio conflicts now appear as inline review cards. A station row keeps the draft visible for review.
- Likes, ratings, playlists, shares, radio stations, podcast changes, and playback notices explain when changes are saved on the device for later server sync. Radio edits that conflict with a server change now identify the conflict and retained device edit. Podcast lists refresh after confirmed changes and preserve the displayed list when a read fails.
- Home, Library, Downloads, list pages, menus, empty states, loading states, message bars, typography, motion, and pressed feedback now follow one visual and behavioural system.
- Search is a primary bottom-navigation destination and supports suggestions, grouped results, paging, playback, and scroll restoration.
- Playlist editing writes the exact visible order, honours read-only ownership, supports clearer sorting and favourites, and updates saved sections immediately. Playlist creation, deletion, and supported metadata and track edits can wait for delivery; conflicts use inline server-version or apply-edit choices when supported. Using the server version discards the queued edits involved.
- Album and artist pages open from saved data first, keep their content on refresh failures, and refresh automatically after a failed load when connectivity returns.
- Each API call uses a fresh authentication salt, while HTTP and artwork cache keys exclude credentials and survive address changes.
- Playback retries are bounded during server outages so the device can sleep; short connection changes still recover automatically.
- Server reachability is request-driven instead of polling an unreachable server in the background.
- Notifications, widgets, the mini player, bookmarks, now-playing reports, and screen repositories perform less repeated work.
- The database is now schema 35, with guarded migrations, server-scoped library data, saved screen extras, pending plays, and one row per local play for top-song ranking.
- One offline message, "You're offline, and nothing is saved on your device yet", replaces "Offline" and "Not available offline" on every section and screen; Albums and Artists now follow the same rules as the other lists (saved list, "Couldn't update", "No content") instead of their own status lines, and Your top songs, which reads only the phone, says "No content" when empty, also offline.
- The user guide has been rewritten from scratch around the current editions, server setup, offline behavior, settings, licensing, Play access, privacy, and troubleshooting.
- The README, user guide, and store listing now show screenshots captured from the current Android app.

### Fixed

- Offline playlist removals preserve tracks added on the server while waiting to reconnect when the saved order makes the removal unambiguous, and Library and playlist details show matching track counts.

- Opening Library → Albums → Show all no longer crashes while the catalogue view is being created.
- Refreshing inside a playlist now updates its track list and the song count and duration shown in Home, Library, and Show all. Reopening a playlist checks the server for current tracks.
- Switching music folders now shows the new folder's saved Home and Library content immediately and forces online refreshes; offline switches retain saved content and refresh after reconnecting.
- The Albums and Artists screens, Search, and folder-scoped song lists now reload when the selected music folder changes.
- Empty Genres and other whole-list screens now show "No content"; Playlists and Radio keep their contextual empty states.
- Pulling to refresh the Library tab now refreshes its Albums and Artists sections.
- Saved views now refresh under their normal freshness, reconnect, pull, and background policies instead of automatically checking for a same-address library replacement on foreground entry.
- Continue listening is reconciled per server, while resume points waiting to upload are kept.
- Forced refreshes can no longer be swallowed by an earlier background pass that skipped or already completed.
- Online star changes appear immediately and queued changes are retained until the server accepts them or confirms the item is gone.
- Songs already held in the streaming cache can be found again offline, including at a different cached quality.
- Media errors returned with HTTP 200 are no longer played, cached, downloaded, or mistaken for cover art.
- Missing optional server fields, empty lists, scan status without a count, malformed lyrics, and unsupported operations no longer crash or strand screens.
- Playlist deletions, empty playlist answers, local edits, pins, sorting, and search state remain consistent across screens.
- Album playback controls recover when tracks arrive; shuffle no longer mutates the displayed track order; background refresh no longer rebuilds the list.
- Server switches, sign-ins, and background-refresh settings continue to be observed in release builds.
- Player state survives configuration changes and the full player no longer collapses after rotation.
- The play/pause buttons of the full player and the mini player always show the same icon, and no longer flip between Play and Pause while a song is retried after the server could not be reached: both keep Pause, with the loading ring, until playback starts or the retries give up. A tap does what the icon shows.
- AMOLED fields, buttons, dividers, sheet buttons, large-text headers, and touch targets are visible and accessible.
- Debug and diagnostic logs redact credentials and never write media URLs containing authentication data.
- Android 7 compatibility for server tests, exported logs, migrations, WorkManager, and the shared test suite.

### Removed

- In-app release checking and the related update screen and dialog.
- The blocking server-unreachable dialog in favour of the shared offline indicator.
- The multi-page introduction, battery-optimisation prompt, obsolete song-ID chips, unused navigation actions, and unused API/search code.
- Obsolete branding artwork, stale distribution links, and third-party funding metadata that did not belong to Cithara.

[4.33.0]: https://github.com/tetherless-labs/cithara/compare/v4.32.0...v4.33.0
