Ampache 8.4.0 ignores a lower-case `range` request header (as HTTP/2 sends it), so seeking fails behind an HTTP/2 proxy (fixed in 8.5.0)

### Status
**Documented upstream and already fixed** in Ampache 8.5.0 according to its release notes (https://github.com/ampache/ampache/releases/tag/8.5.0). **Not reproduced** in the Cithara test environment, whose servers are reached over HTTP/1.1. Kept here as a known limitation of the tested version, not as a report to file.

### What happens
HTTP header names are case-insensitive (RFC 9110 §5.1), and HTTP/2 sends them in lower case. Ampache 8.4.0 reads only `Range`, so a `range` header is ignored and the whole file is sent from the start.

### Impact on clients
On an Ampache 8.4.0 server behind a reverse proxy that speaks HTTP/2 to it, seeking and resumed downloads restart from the beginning. Moving to Ampache 8.5.0 or later removes it.
