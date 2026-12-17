# Client contract

This page is the public contract between the Server and its callers. Send the two client headers, and ignore what you
do not know in a response. A caller is any program that sends requests to `/api/`, such as the browser SDK.

The route list is in [api-routes.md](../api-routes.md). The rules on this page add to the token and `UDAN-Realm`
rules there; they do not replace them.

## Request headers

Two headers identify the caller.

| Header | Value | Who sets it |
|---|---|---|
| `UDAN-SDK-Version` | A [Semantic Versioning 2.0.0](https://semver.org/spec/v2.0.0.html) version, for example `0.15.0` | The SDK, on every request |
| `UDAN-Client` | `product/version` with an optional comment, for example `example-app/2.3.0 (nightly)` | The application that embeds the SDK, or a first-party server-side caller |

- `UDAN-Client` uses the grammar of `User-Agent` in
  [RFC 9110, section 10.1.5](https://www.rfc-editor.org/rfc/rfc9110#section-10.1.5).
- The first product in `UDAN-Client` names the caller.
- The Server treats an empty header as a missing header.
- The Server treats a `UDAN-SDK-Version` that is not a semantic version as a missing header.
- The Server does not check the grammar of `UDAN-Client`. Any value that is not empty counts as a client name.
- SDK releases before `0.15.0` send `X-SDK-Client`. The Server accepts that header and ignores it in the version rules.
- Browser code on another origin can send `UDAN-SDK-Version`, `UDAN-Client` and `X-SDK-Client`.

## Version rules

The minimum SDK version is `0.15.0`. The Server compares versions by Semantic Versioning precedence. A pre-release
such as `0.15.0-rc.1` is therefore below `0.15.0`. Dates use the Server clock.

| `UDAN-SDK-Version` | `UDAN-Client` | Until 2027-01-31 (UTC) | From 2027-02-01 (UTC) |
|---|---|---|---|
| Below `0.15.0` | Any | Refused | Refused |
| `0.15.0` or higher | Any | Passes | Passes |
| Missing | Present | Passes | Passes |
| Missing | Missing | Passes | Refused |

The change happens at `2027-02-01T00:00:00Z`.

The Server never applies these rules to:

- a CORS preflight (`OPTIONS`) request
- a path outside `/api/`, such as `/q/health`

A request that passes these rules still needs everything else its route needs. When a request has more than one
fault, do not depend on which error the Server reports.

## Error format

The errors listed below use [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) Problem Details, with the content
type `application/problem+json`:

- an error that an exception mapper of the Server writes, including a constraint violation and an unexpected error
- the `400` for a missing `UDAN-Realm` header
- the [client version refusal](#client-version-unsupported)

| Member | Type | Meaning |
|---|---|---|
| `type` | string (URI) | Identifies the kind of problem |
| `title` | string | Short summary |
| `status` | number | The HTTP status code |
| `detail` | string | Explanation of this occurrence |

- Constraint violations also carry `violations`: an object that maps each field name to its message.
- A body can carry more members, such as `timestamp`. The missing-realm error keeps its `error` member.
- The status code of an existing error does not change.
- The only `type` with a meaning for callers is the one that ends with `client-version-unsupported`. Do not depend on
  other `type` values, or on the text of `title` and `detail`.
- Other errors can have an empty body or a different body. An example is the `401` for a missing token. Read the
  status code first, and accept any body.

## Client version unsupported

The Server refuses a request under the [version rules](#version-rules) with status `400` and this body:

```json
{
  "type": "https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/docs/api/client-contract.md#client-version-unsupported",
  "title": "Client version unsupported",
  "status": 400,
  "detail": "Upgrade the client to SDK 0.15.0 or later.",
  "minVersion": "0.15.0",
  "upgradeUrl": "https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/docs/api/client-contract.md#client-version-unsupported"
}
```

| Member | Value |
|---|---|
| `type` | The URL of this section |
| `status` | `400` |
| `minVersion` | The lowest SDK version that passes: `0.15.0` |
| `upgradeUrl` | The same URL as `type` |

- Recognize the refusal by a `type` that ends with `client-version-unsupported`. Do not use the status code: many
  other errors are also `400`.
- Read `minVersion` from the body. Do not copy the number into your code.
- Do not send the request again. The same client version gets the same answer.
- Browser code on another origin can read this response.

**To fix it:** upgrade the SDK to `0.15.0` or later. A caller that does not use the SDK sends `UDAN-Client`.

## Vote API

Cast a vote with `POST /api/votes`, and remove it with `DELETE /api/votes/{id}/{userSessionId}`.

| Method and path | Replaces | Behavior |
|---|---|---|
| `POST /api/votes` | `POST /api/votes/addVote` | Same request body and same response |
| `DELETE /api/votes/{id}/{userSessionId}` | `DELETE /api/votes/deleteVote/{id}/{userSessionId}` | Same behavior |

- The request body of `POST` holds `sequenceid`, `upvote` and `downvote`. The response is the recording with its
  votes. A missing `sequenceid` gives `400`, and an unknown recording gives `404`.
- `DELETE` removes only the vote of the caller on recording `{id}`. The Server ignores `{userSessionId}`. A caller
  with no vote on that recording gets `404`. Success gives `204`.
- The `GET` paths under `/api/votes/` do not change.

## Deprecated vote paths

`POST /api/votes/addVote` and `DELETE /api/votes/deleteVote/{id}/{userSessionId}` are deprecated. Move to the
[new vote paths](#vote-api) before 2027-02-01. The Server can remove the old paths from that date.

The old paths answer with these response headers:

```http
Deprecation: @1797206400
Sunset: Mon, 01 Feb 2027 00:00:00 GMT
Link: <https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/docs/api/client-contract.md#deprecated-vote-paths>; rel="deprecation"
```

| Header | Meaning | Standard |
|---|---|---|
| `Deprecation` | Deprecated since 2026-12-14T00:00:00Z, written as `@` and Unix time | [RFC 9745](https://www.rfc-editor.org/rfc/rfc9745) |
| `Sunset` | The paths can stop working from this time | [RFC 8594](https://www.rfc-editor.org/rfc/rfc8594) |
| `Link` with `rel="deprecation"` | The URL of this section | [RFC 9745](https://www.rfc-editor.org/rfc/rfc9745) |

Browser code on another origin can read all three headers. A response that fails before it reaches the vote logic,
such as a `401`, can lack them.

## Tolerant reader

A caller must accept a response that holds more than it knows:

- Ignore unknown response fields.
- Ignore unknown enum values. Do not fail the whole response because of one.

The Server can add fields and enum values at any time, without a new SDK minimum version.

## Support window

The Server supports these SDK minor versions, such as `0.15` or `0.16`:

- every SDK minor released in the last 6 months
- at least the two latest SDK minors, even when they are older

The Server gives 90 days notice before it retires a minor. The window starts with `0.15.0`. Releases before `0.15.0`
are outside it: the [version rules](#version-rules) set their end date.

This written window is required because the Server and its callers never deploy together
([workspace ADR 0003][workspace-adr-0003]). Browser extensions update over days to weeks per store, hosted Client
`<script>` pages update all at once on deploy, and host apps pinning the npm SDK stay on old versions indefinitely.
Waiting for traffic from an old version to reach zero is therefore not a reliable retirement signal.

[workspace-adr-0003]: https://github.com/Digital-Assistant/udan-workspace/blob/dev/docs/adr/0003-distribution-channels-and-release-decoupling.md
