# Subsonic contract fixtures

One JSON file per operation and scenario, replayed through a mock server by the contract tests:

```
app/src/test/resources/subsonic/<server>-<serverVersion>/<operation>/<scenario>.json
```

Examples: `navidrome-0.64.2/getAlbum/multi-disc.json`, `spec-dfbfccf/ping/ok.json`. The folder name is
`<metadata.server>-<metadata.serverVersion>`, the file name is `<metadata.scenario>.json`, and the
loader rejects a fixture whose path disagrees with its metadata. Specification examples live under
`spec-dfbfccf/`. Folders called `loader-test-*` belong to `FixtureLoaderTest` (they hold one
deliberately broken fixture); tests that walk the whole tree must skip them.

Code, in `app/src/test/java/com/gesaracino/cithara/testutil/subsonic/`:

| Class | Job |
|---|---|
| `Fixture`, `FixtureLoader` | the data model and the validating loader: `FixtureLoader.load("navidrome", "0.64.2", "getAlbum", "multi-disc")` or `load("spec-dfbfccf/ping/ok.json")` |
| `FixtureDispatcher` | a mockwebserver3 `Dispatcher` that serves fixtures by operation and scenario and records which were served |
| `RequestAssertions` | assertions on the request Cithara sent: method, path, parameters, encoding, credential shape |

## Format (`formatVersion` 1)

```json
{
  "formatVersion": 1,
  "metadata": {
    "server": "navidrome",
    "serverVersion": "0.64.2",
    "imageDigest": "sha256:0000000000000000000000000000000000000000000000000000000000000000",
    "operation": "getAlbum",
    "scenario": "multi-disc",
    "recordedAt": "2026-11-26",
    "expected": "Cithara lists 12 tracks over two discs, ordered by disc then track number.",
    "specRef": "Endpoints/getAlbum.md",
    "source": "recorded"
  },
  "request": {
    "method": "GET",
    "path": "/rest/getAlbum",
    "query": {
      "u": "{{u}}",
      "t": "{{t}}",
      "s": "{{s}}",
      "v": "1.16.1",
      "c": "Cithara",
      "f": "json",
      "id": "al-123"
    }
  },
  "response": {
    "status": 200,
    "headers": { "Content-Type": "application/json" },
    "body": { "subsonic-response": { "status": "ok", "version": "1.16.1" } }
  }
}
```

Unknown keys are an error everywhere, so a typo is caught instead of ignored.

### Top level

| Field | Required | Content |
|---|---|---|
| `formatVersion` | yes | Integer, `1`. A change of format raises it; the loader refuses a version it does not read. |
| `metadata` | yes | See below. A fixture without it, or with any field missing or blank, fails to load; the message lists every missing field. |
| `request` | yes | The request Cithara is expected to send. |
| `response` | yes | The answer to replay. |

### `metadata` (all nine fields required, all text)

| Field | Content |
|---|---|
| `server` | Server name, letters, digits, `.`, `_`, `-`: `navidrome`, or `spec` for specification examples. Names a folder. |
| `serverVersion` | The version the answer comes from (`0.64.2`), or the specification commit (`dfbfccf`). Names a folder. |
| `imageDigest` | The pinned container image digest, `sha256:` and 64 lower-case hex digits. Required in that form when `source` is `recorded`; `n/a` otherwise. |
| `operation` | The Subsonic operation (`getAlbum`); must match the last segment of `request.path`. Names a folder. |
| `scenario` | The case (`multi-disc`, `wrong-password`, `empty`). Lower-case words with `-`. Names the file. |
| `recordedAt` | ISO date (`yyyy-MM-dd`): the recording, or for a hand-written fixture the day it was written. |
| `expected` | Hand-written: the behaviour the replay must show in Cithara. Kept across re-recordings (TEST-004). |
| `specRef` | The specification page (`Endpoints/getAlbum.md`). For a `source-derived` fixture: the server's source file and line that is the evidence. |
| `source` | `recorded` (from a Docker server), `specification-example` (an example of the specification), or `source-derived` (written from the server's source while its recordings do not exist; replaced by the recording, and never kept once one exists). |

### `request`

| Field | Required | Content |
|---|---|---|
| `method` | yes | `GET`, `POST` or `HEAD`. |
| `path` | yes | The path Cithara sends, no query, ending `/rest/<operation>` or `/rest/<operation>.view` (a base path before `/rest` is allowed). |
| `query` | no | Object: parameter name to a string, or to an array of strings for a repeated parameter (`songId`). Numbers are read as text. |
| `form` | no | The same, for the form-encoded body of a `POST`. |

**Credentials are never stored.** In `query` and `form`, the parameters `u`, `p`, `t`, `s` and
`apiKey` (compared without regard to case) must hold their placeholder, `{{u}}`, `{{p}}`, `{{t}}`,
`{{s}}`, `{{apiKey}}` (the name between double braces, spelled as the parameter is). Any other
value is refused, and the error names the field, never the value. `RequestAssertions.matchesFixture`
checks a real request against the fixture: every other parameter must be equal; for a credential
placeholder only the shape is checked (`t` is 32 lower-case hex digits, the others are non-empty).
Host names and addresses do not belong in a fixture either (nor in `body`); the recorder replaces them.

### `response`

| Field | Required | Content |
|---|---|---|
| `status` | yes | HTTP status, 100 to 599. |
| `headers` | no | Object: header name to a string or an array of strings. `Set-Cookie`, `Cookie` and `Authorization` headers must hold a placeholder (`{{Set-Cookie}}`). |
| `body` | one of three | A string (any text: JSON, XML, plain), or a JSON object or array that is replayed in compact form. |
| `bodyFile` | one of three | A file name, relative to the fixture's folder, for a long answer. No `..`, no absolute path; the file must exist. |
| `binary` | one of three | For `stream`, `download`, `getCoverArt`: `{"firstBytesHex": "<at most 64 bytes>", "sha256": "<64 hex>", "length": <bytes, optional>}`. The replay serves the first bytes as the whole body. |

At most one of `body`, `bodyFile` and `binary` is given; none means an empty body.

On replay, `FixtureDispatcher` drops the caching headers (`Cache-Control`, `Expires`, `Pragma`,
`ETag`, `Last-Modified`, `Age`), so that OkHttp's cache cannot answer a repeated request, unless
the test asks for them (`keepCachingHeaders = true`). It always drops the transport headers
(`Content-Length`, `Content-Encoding`, `Transfer-Encoding`, `Connection`, `Keep-Alive`): the body is
stored decoded.

## Using it in a test

```kotlin
val fixture = FixtureLoader.load("spec-dfbfccf/ping/ok.json")
val dispatcher = FixtureDispatcher(listOf(fixture))   // or .add("navidrome", "0.64.2", "getAlbum", "multi-disc")
mock.dispatcher = dispatcher                           // mockwebserver3 MockWebServer

// ... drive the real client ...

RequestAssertions.of(mock.takeRequest(5, TimeUnit.SECONDS)!!)
    .matchesFixture(fixture)
    .parameter("id", "al-123")
    .tokenCredentials(user = "tester", password = "sesame")
check(dispatcher.served == listOf(fixture.id))
```

- An operation without a fixture is answered **404** with a text body naming it
  (`No fixture for operation 'getFoo'. Operations with fixtures: ...`), and listed in
  `dispatcher.unmatched`.
- An operation with several scenarios needs `dispatcher.select("getAlbum", "multi-disc")`; without a
  selection the answer is **409** naming the scenarios.
- `RequestAssertions` messages name the method, the path, parameter names and the test's expected
  values; never the query string or a secret.

## The parse-all test

`ParseAllFixturesTest` (`app/src/test/java/com/gesaracino/cithara/subsonic/contract/`, TEST-013)
walks this whole folder: every `*.json` fixture is a test case named by its path, so adding a
fixture adds two cases (it parses; it holds no credential) without a code change. It skips the
`loader-test-*` folders and the `bodyFile` files that fixtures point at. For each fixture it:

- reads `response.body` through `ApiResponse` with the Gson of `RetrofitClient`, requires the
  `subsonic-response` wrapper and a `status` of `ok` or `failed`;
- for `ok`, requires the payload of the operation's model (`getIndexes` -> `Indexes`,
  `getMusicDirectory` -> `Directory`, `getAlbumList2` -> `AlbumList2`, ...), unless the operation
  has none (`ping`, `star`, ...) or servers may leave it out (`getPlayQueue` of a never saved
  queue); for `failed`, requires `error.code` to parse;
- skips a binary answer (`response.binary`), with the reason in the report; skips too an answer that
  is not JSON and is not a Subsonic answer of a `f=json` request: XML sent to a request without
  `f=json` (Cithara always sends it), or a refusal of the web server (HTTP 414, 404 HTML page);
- accepts an `ok` answer without payload where a server has none to give: `getSimilarSongs` and
  `getSimilarSongs2` (Gonic without a Last.fm key), `getLyrics` (LMS, Ampache), `getPlayQueue`;
- fails on an operation that has no model: add it to `ParseAllFixturesTest.OPERATIONS` together
  with the first fixture of a new operation;
- scans the request, headers and body for credential-shaped values outside the placeholders
  (AT-07), and never prints the value it found.

**A parse failure that is known and tracked is declared in the fixture**, in `metadata.expected`,
which then starts with `parse-failure, <id>`: the id is a finding (`F-29`) or a follow-up
(`FU-35`), optionally written `parse-failure, finding F-29`, then `:` and the description. The
test then asserts that the fixture does not parse, and fails once it does, so the declaration is
removed when its cause is fixed. Any other fixture that does not parse fails the test. Declare a
failure only when the fixture is correct and the app is not (a specification example that the app
cannot read yet); never to hide a wrong fixture. Declared today:

| Fixture | Declared | Cause |
|---|---|---|
| `spec-dfbfccf/getIndexes/example.json` | `parse-failure, FU-35` | the second index group sends its single artist as an object, not a list (tolerant list reading, not scheduled; no supported server sends that shape) |
| `lms-3.82.0/ping/missing-client-name.json` | `parse-failure, FU-79` | LMS 3.82.0 answers a request without `c` in XML even when `f=json` is asked; Cithara always sends `c`, so no effect in the app |

## Updating fixtures

Recorded fixtures are written by the recorder (TEST-004), which replaces credentials by the
placeholders above and keeps the hand-written `expected` and `specRef` of an existing fixture. The integration
suites' live route (`LiveRoute`) writes a fixture only for an operation whose scenario the case named with
`live.scenario(...)`: a request without that call is forwarded and answered but not written (it would be an `ok`
file holding whatever the server answered, and `LibraryRemoteContractTest` takes `ok` as the baseline of an
operation); the run prints `INTEG-LR not recorded (no scenario named): <operation> x<count>` for it. See
"Updating fixtures when a server version changes" in `docs/api/plans/API_TEST_COVERAGE_PLAN.md`
(section 11).
