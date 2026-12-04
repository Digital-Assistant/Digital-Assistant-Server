# Dependency scanning and performance smoke policy

`scripts/ci/scan.sh` enforces a vulnerability ratchet over `gradle.lockfile` using `osv-scanner.toml` and gates
`CI Gate` in `.github/workflows/ci.yml`.
Any newly introduced advisory above the committed baseline or any expired ignore entry fails the build.

## How the OSV-Scanner ratchet works

`scripts/ci/scan.sh` downloads the pinned `osv-scanner` binary, verifies its SHA-256 checksum, and runs it with
`--config=osv-scanner.toml` against `gradle.lockfile`.

- **Baseline cap:** `docs/agentic-readiness/digital-assistant-server-quality-baseline.json` caps recorded debt at
  `101` advisories across `29` packages (review date `2026-12-24`).
- **Ratchet rule:** `scripts/ci/check-baseline.sh osv` fails if unignored advisories or affected packages rise above
  the baseline. Lower counts always pass and should be committed in the baseline file.
- **Block rule:** Setting `SCAN_MODE=block` fails on any unignored advisory. In `ratchet` mode, once the baseline
  reaches `0`, any unignored `HIGH` or `CRITICAL` advisory fails `CI Gate`.

## Managing ignores and expiry dates

Record temporary suppressions in `osv-scanner.toml` using `[[IgnoredVulns]]` entries:

```toml
[[IgnoredVulns]]
id = "GHSA-xxxx-xxxx-xxxx"
ignoreUntil = 2026-12-24
reason = "Transitive dependency awaiting Quarkus BOM upgrade"
```

Follow these rules when updating `osv-scanner.toml`:

1. Set a specific advisory `id` and a clear `reason`.
2. Set `ignoreUntil` in `YYYY-MM-DD` format for the next review date.
3. Run `scripts/ci/scan.sh --self-test` locally after changing ratchet scripts or config.
4. Remove entries and lower `osv_advisories` in the baseline file when dependencies upgrade.

Expired `ignoreUntil` dates cause `scripts/ci/scan.sh` to exit non-zero so debt cannot silently stay ignored.

## Running the k6 performance smoke test

`scripts/perf/search-smoke.js` checks `GET /api/user/getsessionkey` and `GET /api/search/all` latency and error
rates (`http_req_failed < 0.01`, `p(95) < 500ms`).
Run it manually with `k6` or trigger `.github/workflows/perf-smoke.yml` via `workflow_dispatch`:

```bash
BASE_URL="http://127.0.0.1:11081" UDAN_REALM="UDAN" k6 run scripts/perf/search-smoke.js
```

Pass `AUTH_TOKEN` when testing authenticated `GET /api/search/all` `200` responses; without `AUTH_TOKEN`, the script
asserts `GET /api/search/all` fails closed with `401`.

## Related pages

- [Branch protection](../branch-protection.md)
- [Flyway expand-and-contract](flyway-expand-and-contract.md)
- [Contributing guide](../../CONTRIBUTING.md)
