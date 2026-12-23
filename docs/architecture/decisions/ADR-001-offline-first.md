# ADR-001: The phone's database is what the user sees

| | |
| --- | --- |
| **Status** | Accepted on 2026-12-23 |
| **Decided** | 2026-12-16 (schema changes need approval), 2026-12-17 (saved content first), 2026-12-23 (one definition of offline, no polling, bounded retries, HTTP cache as a fallback) |
| **Related** | [ADR-002](ADR-002-outgoing-changes.md), [ADR-005](ADR-005-refresh.md), [ADR-006](ADR-006-no-circuit-breaker.md) |
| **Compliance** | [Coverage and gaps](../../testing/REGRESSION_COVERAGE.md#adr-001) |

## Context

People use Cithara on trains, on a home network without internet, and with a music server that is sometimes switched off. A screen that waits for the server is then slow or empty.

## Decision

The local database (Room) is the source of the saved data that screens show. A screen shows what is saved at once and refreshes it in the background. An answer from the server updates the database, and the screen follows the database.

## Invariants

| Id | Rule | Why |
| --- | --- | --- |
| **001-1** | Saved content is shown at once, and it stays when a refresh fails | The library stays usable without a wait and without a network |
| **001-2** | A failed, incomplete or ambiguous answer never deletes saved data | A lost connection or a server fault does not prove that something was deleted |
| **001-3** | The app counts as offline only on evidence, and all its parts use the same definition. A local network without internet is not offline, and neither is a slow server | A self-hosted server often lives on such a network. Two definitions would give contradicting screens |
| **001-4** | The app never contacts a server at intervals only to see whether it is there. Every automatic retry has a limit; after it, the work waits for an event such as a new connection or the user's action | Battery, data, and load on small servers |
| **001-5** | An app update keeps the user's data. Upgrade paths that work today stay supported. Dropping data is an exception that needs the maintainer's explicit approval | The database holds changes and history that exist nowhere else |

## Not invariants

| Kind | Item |
| --- | --- |
| Design decision | An operation without its own saved data may be answered from the HTTP cache while the server cannot be reached. This never replaces a pull to refresh ([ADR-005](ADR-005-refresh.md)) |
| Mechanism | Freshness times; which operations use the HTTP cache; separate saved copies of artist information and top songs; table and key layout; the shared screen-state components |
| Limitation | Some long lists are saved only in part, and offline search finds saved albums, artists and playlists but only downloaded songs. The reasons were not recorded; this will be assessed |
| Limitation | Database versions 1 to 9, and a downgrade of the app, have no migration: the database is created again. This is an exception for old installations, not a policy for new versions |

## Rejected alternatives

| Alternative | Reason |
| --- | --- |
| Use Android's "validated internet" as the test for online | A local network without internet never passes it |
| Create the database again whenever a migration is missing | It would delete the user's data |

## Where it applies

Every screen with saved server data. **Not:** folders, podcast lists and shares, which have only the HTTP cache, and features that need the server, such as an instant mix. Details: [Offline-first architecture](../OFFLINE_FIRST.md) §4 to §6 and §10.
