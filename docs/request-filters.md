# Request filters and security headers

Two filters are off in the `dev` profile: `SecurityHeadersFilter` and `XssSanitizationFilter`. Both run in every
other profile (`test`, `prod`). Do not assume a header seen in production also appears on a local `dev` run.
This is an explanation and reference page.

## Order of a request

The diagram shows the order from the code comments and annotations. The Quarkus handler priorities (300, 260, 250,
200) come from `config/ClientVersionFilter.java` and `config/RequireRealmFilter.java`. A higher priority runs first.

```mermaid
flowchart LR
    A[Request] --> B[CORS handler 300]
    B --> V[ClientVersionFilter 260]
    V -->|unsupported client| W[400 problem+json]
    V --> C[RequireRealmFilter 250]
    C -->|no UDAN-Realm| X[400 problem+json]
    C --> D[Authentication 200]
    D -->|no token| Y[401]
    D --> E[XssSanitizationFilter]
    E --> F[LoggingFilter]
    F --> G[Resource]
    G --> H[SecurityHeadersFilter]
    H --> I[Response]
```

The `400` and `401` answers come from Quarkus HTTP handlers, before the JAX-RS filters. They carry no security
headers. The `401` part follows from the handler order, and no test checks the headers on it.

## Client version rules

`ClientVersionFilter` applies the [version rules](api/client-contract.md#version-rules) to `/api/` requests. It never
refuses an `OPTIONS` request or a path outside `/api/`. It resolves path forms such as `//api/`, `/q/../api/` and
`/%61pi/` before it tests the prefix.

It runs after the CORS handler, so browser code on another origin can read the refusal. It runs before
`RequireRealmFilter` and authentication for these reasons:

- A caller that must upgrade learns that first, even when its request also lacks a realm or a token.
- The answer does not depend on who the caller is.

The filter counts each request that it refuses in `udan_client_requests_total`. `LoggingFilter` counts the requests
that pass.

| Setting | Default | Meaning |
|---|---|---|
| `udan.client.min-sdk-version` | `0.15.0` | The lowest `UDAN-SDK-Version` that passes |
| `udan.client.missing-header-allowed-until` | `2027-01-31` | Last UTC date on which a request with no client header passes |

The `%test` profile sets the date to `9999-12-31`, so tests that send no header keep passing.

## Error bodies

The missing-realm `400`, the client version `400` and the errors of the two exception mappers are `application/problem+json`. The
[client contract](api/client-contract.md#error-format) lists the members. `config/ProblemDetails.java` builds these
bodies, for the mappers and for HTTP filters. Use it for a new error of this kind.

## Filters

| Filter | File | Runs | Profiles |
|---|---|---|---|
| `ClientVersionFilter` | `config/ClientVersionFilter.java` | Quarkus HTTP handler, priority 260 | All |
| `RequireRealmFilter` | `config/RequireRealmFilter.java` | Quarkus HTTP handler, priority 250 | All. Off only when `udan.realm.required=false` (set for `%test`) |
| `XssSanitizationFilter` | `config/XssSanitizationFilter.java` | JAX-RS request filter, `@PreMatching` | `@IfBuildProfile("!dev")`: off in `dev` |
| `LoggingFilter` | `config/LoggingFilter.java` | JAX-RS request and response | All. Puts `X-Correlation-ID` (or a new UUID) in the log context |
| `SecurityHeadersFilter` | `config/SecurityHeadersFilter.java` | JAX-RS response filter | `@UnlessBuildProfile("dev")`: off in `dev` |

`XssSanitizationFilter` cleans every query parameter and the JSON body of `POST`, `PUT` and `PATCH`. The body limit
is `udan.sanitizer.max-body-size` (default `5M`); above it the answer is `413`.

## Headers added by `SecurityHeadersFilter`

The filter adds these seven headers to every JAX-RS response outside the `dev` profile
(`SecurityHeadersFilterTest` checks them):

| Header | Value |
|---|---|
| `X-Content-Type-Options` | `nosniff` |
| `X-Frame-Options` | `DENY` |
| `X-XSS-Protection` | `1; mode=block` |
| `Strict-Transport-Security` | `max-age=31536000; includeSubDomains` |
| `Content-Security-Policy` | `default-src 'self'` |
| `Referrer-Policy` | `strict-origin-when-cross-origin` |
| `Permissions-Policy` | `camera=(), microphone=(), geolocation=()` |

The filter uses `add`, not `set`. A reverse proxy that adds the same header gives a response with two values.

## Why CONVENTIONS.md changed

[CONVENTIONS.md, section 11](../CONVENTIONS.md#11-input-safety) said both filters "apply to every request". The code
disagrees: both are off in the `dev` profile, and the security headers apply to responses that pass through JAX-RS.
The section now says so and links here.
