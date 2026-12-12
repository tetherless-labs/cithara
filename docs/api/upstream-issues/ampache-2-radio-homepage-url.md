Subsonic API: `createInternetRadioStation` and `updateInternetRadioStation` fail without `homepageUrl`

### Environment
- Ampache 8.4.0, Docker image `ampache/ampache:8.4.0`, Subsonic / OpenSubsonic API
- Requests as `GET /rest/<operation>?u=<user>&t=<token>&s=<salt>&v=1.16.1&c=<client>&f=json&...`

### What happens
The Subsonic API marks `homepageUrl` as optional for both operations. Without it, Ampache answers a generic error and creates or changes nothing:

| Request | Expected | Actual |
|---|---|---|
| `createInternetRadioStation?streamUrl=<url>&name=<name>` | the station is created | error 0 "Error creating response.", no station |
| `createInternetRadioStation?streamUrl=<url>&name=<name>&homepageUrl=` (empty) | the station is created | error 0 "Error creating response.", no station |
| `createInternetRadioStation?streamUrl=<url>&name=<name>&homepageUrl=%20` (a single space) | the station is created | `ok`; the station is stored with an empty home page |
| `updateInternetRadioStation?id=<id>&streamUrl=<url>&name=<name>` | the station is updated | error 0 "Error creating response.", unchanged |

### Steps to reproduce
1. `GET /rest/createInternetRadioStation?streamUrl=http://example.org/stream.ogg&name=Test&<auth>`
2. The answer is `{"status":"failed","error":{"code":0,"message":"Error creating response."}}` and `getInternetRadioStations` does not list it.

### Likely cause
The handlers read `homepageUrl` without a default, so a missing value raises an error inside the handler, which the API turns into error 0: `OpenSubsonic/Handler/InternetRadioHandler.php`, lines 66 and 166 at tag 8.4.0. An empty value fails the same way because the request parser drops empty and zero values (see the separate report on `0`-valued parameters).

### Suggested fix
Treat a missing or empty `homepageUrl` as no home page.
