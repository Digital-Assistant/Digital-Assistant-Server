# Release process

Releases are cut by Release Please, from the `master` branch. Feature work never goes to `master` directly.

## How a release happens

1. Changes land on `dev` as squash commits. Each commit message is the pull request title, so it must be a
   Conventional Commit (`feat: ...`, `fix: ...`). The `PR Title` workflow checks it.
2. When `dev` is ready to ship, a maintainer opens a pull request from `dev` into `master` and merges it.
3. A push to `master` runs `.github/workflows/release.yml`. The job runs Release Please with
   `release-please-config.json` (release type `simple`, one package at the repository root). Release Please reads the
   Conventional Commit titles since the last release to choose the version bump. It then opens or updates the
   release pull request. When that pull request is merged, it creates the tag `vX.Y.Z` and the GitHub release.
4. Release Please writes `CHANGELOG.md` and updates the version in `.release-please-manifest.json`, `version.txt` and
   `build.gradle` (listed in `extra-files`). These changes come through the release pull request, not by hand.
5. When a release is created, the same workflow opens a back-merge pull request from `master` into `dev`. The version
   and the changelog then return to `dev`.

## Who does what

- **Maintainers** oversee releases and approve release pull requests.
- **Agents** may push their own branch, open pull requests, and merge pull requests (`gh pr merge`) — including
  `dev` -> `master`, release, and back-merge pull requests — only after receiving explicit permission from the user
  and confirming CI checks are green. Agents never push directly to `dev` or `master`, force-push, or tag or publish
  a release manually without explicit user permission. This matches `AGENTS.md`.
- **The release workflow** is the only thing that creates tags and releases. It needs a GitHub App token, not the
  default token, so the pull requests it opens start the required checks.

## Checking a release

- The tag is `vX.Y.Z` and matches the version in `build.gradle`.
- `CHANGELOG.md` on `master` lists the changes of that release.
- The `Image` workflow builds the container image on each push to `dev` and on each release tag. The deploy workflows
  are started by hand (`workflow_dispatch`): the test deploy takes an image digest or the newest `dev` image.

## Shipping a release to TEST and PROD

A deploy ships an image digest, not a tag. TEST and PROD run the same digest.

1. **Config first.** When a release needs a new key in an environment's own config (not in the image), add it to
   TEST and PROD before the deploy. Examples: a new request header in `quarkus.http.cors.headers`, or
   `udan.client.known-products`. The PROD deploy refuses a config that lacks a key TEST's config has, so TEST goes
   first. List such keys in the release pull request.
2. **TEST.** Run `Deploy to TEST` with the digest the `Image` workflow built. `Sanity check TEST` runs
   `scripts/ci/smoke-test.sh` after it. Run the end-to-end tests against TEST.
3. **Dry run PROD.** The owner runs the deploy script on the host with `DRY_RUN=1` for each component. It checks the
   digest and the config keys and changes nothing.
4. **Note the rollback digests.** Write down the digests PROD runs now. The run summary of `Deploy to PROD` lists
   them too, as "previous digest".
5. **PROD.** Run `Deploy to PROD` with explicit digests, so a TEST deploy made in the meantime cannot slip in:

   ```bash
   gh workflow run deploy-prod.yml --ref dev -f component=all \
     -f digest_server=sha256:<64 hex> -f digest_nestjs=sha256:<64 hex>
   ```

   A required reviewer approves the `production` environment. `Sanity check PROD` runs the same smoke test.
6. **Roll back** by running `Deploy to PROD` again with the previous digests. A deploy never rolls the database
   back, so check the release for Flyway migrations before step 5.
7. **SDK and clients last.** When the release changes the client contract (`docs/api/client-contract.md`), the
   Server ships first. SDK and client releases that depend on it follow.

## Shipping to TEST and PROD

A deploy does not wait for a release tag. PROD runs an image digest that was built from `dev` and already ran on TEST.
Follow these steps for each release that reaches PROD (learned in the API compatibility release, December 2026):

1. **Config keys first.** If the release reads a new configuration key, add it to the TEST config and to the PROD
   config before the PROD deploy. The PROD deploy compares key names with TEST and refuses while PROD lacks one.
2. **New request headers.** A header that a browser client sends must be in `quarkus.http.cors.headers` in every
   profile and in the TEST and PROD config. Otherwise the browser preflight fails. A local override file can hide a
   missing header, so test the preflight with the shipped profile.
3. **Deploy TEST, then PROD with the same digests.** Pass the digests explicitly to `Deploy to PROD`
   (`digest_server`, `digest_nestjs`). Deploy no other image to TEST in between, because PROD accepts only a digest
   that TEST ran last or before last.
4. **Write down the rollback digests** that PROD runs before you deploy. A rollback is a new `Deploy to PROD` run
   with them.
5. **Check the client contract after the deploy.** Send a CORS preflight that lists the client headers, then a
   request without client headers, one with an old SDK version and one with the current SDK version. Compare the
   status codes with the contract in `udan.client.*` (`min-sdk-version`, `missing-header-allowed-until`).
6. **Consumers ship after the Server.** An SDK or client that needs the new contract is promoted only after PROD runs
   it. Record each cut-off date, such as `udan.client.missing-header-allowed-until`, with the callers that must ship
   before it.

## Related

- Contribution flow and PR title rule: [`CONTRIBUTING.md`](../CONTRIBUTING.md)
- Agent rules for branches and releases: [`AGENTS.md`](../AGENTS.md)
- Protected-branch settings: [`branch-protection.md`](branch-protection.md)
