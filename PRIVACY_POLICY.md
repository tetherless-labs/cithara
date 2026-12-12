# Privacy Policy for Cithara

**Last updated:** 2026-12-12

Cithara is an open-source Android client for music servers. This policy describes the data handled by the app itself. Your Android distributor, device vendor, music-server operator, and any optional service you choose may have separate policies.

## Summary

- Cithara contains no advertising, analytics, or behavioural-tracking SDKs.
- The Cithara project does not operate a music service and does not receive your library, credentials, listening history, or app settings.
- The app stores the information it needs on your device and communicates with servers and devices you choose.
- The source code is public and can be independently audited.

## Data stored on your device

Depending on the features you use, Cithara stores:

- music-server addresses, usernames, passwords or API secrets, authentication tokens, optional custom HTTP headers, and optional client-certificate aliases;
- app preferences and saved server profiles;
- cached library data, favourites, playlists and pending playlist edits, play history, pending likes, plays, ratings, bookmark positions and deletions, share edits and revocations, pending podcast feed URLs and removals, acknowledged share metadata and ratings, lyrics, radio stations and pending station changes, the current play queue, and pending or acknowledged server queue snapshots;
- downloaded audio, streamed-audio cache entries, artwork, and normal Android cache files;
- diagnostic server-log entries when you enable that feature.

Cithara does not add its own encryption to the application preferences or Room database. Android protects the app's private storage with its application sandbox. Settings exports deliberately omit passwords, client certificates, and headers whose names suggest credentials, but you should still treat an exported backup as private. Similarly, diagnostic log exports are generated only when you explicitly trigger an export; because logs may still contain server hostnames, endpoints, or media identifiers, review them before sharing them publicly.

## Network connections

### Your music server

Cithara sends the credentials and requests required by the Subsonic/OpenSubsonic protocol to each server you configure. Requests can include your username, authentication token or password method, library and media identifiers, favourites, ratings, playlist changes, radio station and podcast actions, bookmarks, queue state, and play reports.

The server address, transport security, account, and server operator are your choice. A plain `http://` address does not encrypt traffic. Review the privacy and retention policy of any server you do not operate yourself.

### Radio Browser

If you search the public radio directory, Cithara connects to [radio-browser.info](https://www.radio-browser.info/). That service receives normal connection information such as your IP address and the request. Cithara does not send your music-server credentials to it.

### Local-network devices

When you use Chromecast, UPnP/DLNA, or Cithara's local-network playback features, the app discovers and communicates with devices on your network. A receiving device may be given a media address that it can fetch from your music server. Its manufacturer or software provider may process data under a separate policy.

### Services used by your server

Features such as scrobbling, artist information, recommendations, or artwork may be implemented by your music server through services such as ListenBrainz or Last.fm. Cithara sends the relevant request to your server; how the server fulfils it is controlled by the server and its configuration.

## Android and distribution services

The Full and Play editions can use Google-provided Android Auto and Cast components. Google Play, Google Play services, your Android device, and your app distributor may independently process installation, update, crash, device, or service telemetry. Cithara does not control those platform-level processes. The Libre edition excludes proprietary Google integrations.

### Google Play Billing

The Play edition connects to Google Play Billing when the app starts, to check whether the one-time Cithara purchase is owned. It also connects when you open the About page and when you start or manage a purchase. Google receives the app package name, product identifier, purchase request, and the account and transaction information needed to provide its billing service. Cithara never receives or stores your payment-card details.

The app keeps a small record on your device that the purchase was confirmed, and the time of an unconfirmed check, so that an unlocked app stays unlocked offline. This record is never sent to the Cithara project and is not included in settings backups. Google retains purchase records under its own policies.

The Play edition's seven-day free trial is calculated locally from the app's installation time. When it ends, playback and new downloads are locked until the one-time purchase is made; nothing about the trial is sent anywhere.

## Permissions

Cithara requests Android permissions only when needed for features such as notifications, nearby-device discovery, local-network access, background playback, or a user-selected download directory. Permission access is used for the requested feature and is not sent to the Cithara project.

## Children

Cithara is a general-purpose music client and does not knowingly collect personal information from children. The project receives no account data from the app. A parent or guardian should review the policies and content of the configured server and distribution platform.

## Retention and deletion

Cithara has no project-operated account or backend and does not retain app data on behalf of users. Data stored by the app remains on your device until you remove it, clear the app's storage, use an available in-app deletion control, or Android evicts cache files. Uninstalling Cithara removes its private app data; music written to a user-selected external folder may remain until you delete it yourself.

Data sent to a music server, a playback device, Radio Browser, Google Play, or another service is retained according to that service's configuration and privacy policy. Delete server-side library activity through the server or its operator. Google Play purchase records are managed through your Google account and cannot be deleted by the Cithara project.

## Developer, source code, and questions

**Developer:** Gerardo Saracino

- Source: [github.com/tetherless-labs/cithara](https://github.com/tetherless-labs/cithara)
- Privacy contact: [open a public issue](https://github.com/tetherless-labs/cithara/issues/new)

Questions, deletion guidance, or corrections can be requested through the issue tracker. It is public, so never include credentials, private server addresses, purchase identifiers, or personal library data.

Security problems must be reported privately as described in [SECURITY.md](https://github.com/tetherless-labs/cithara/blob/main/SECURITY.md), not through a public issue.
