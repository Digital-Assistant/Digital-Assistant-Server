# 0006. Gate breaking API changes with oasdiff and stop Flyway repair in production

- **Status:** proposed
- **Date:** 2026-12-14
- **Deciders:** owner to fill in

## Context

The Server, the SDK and the other callers ship on their own schedules. A Server release must not break a caller that
is already installed. A bad schema migration must not go unnoticed either.

- The API schema that callers see is exported by the build. A change to a resource class or a model can change it.
- Flyway runs the migrations at start ([ADR 0001](0001-flyway-for-schema-migrations.md)). Before this record, every
  profile also ran `repair` at start. That rewrites the Flyway history table to match the files in the image.

## Decision

### Check the API schema against a committed snapshot

[docs/api/openapi.yaml](../api/openapi.yaml) is the committed snapshot of the API. The CI step `Check OpenAPI spec`
runs [scripts/ci/check-openapi.sh](../../scripts/ci/check-openapi.sh). The script exports the schema and then runs two
checks:

1. **Breaking changes.** A version-pinned `oasdiff breaking --fail-on ERR` compares the snapshot with the export.
2. **Drift.** The export must equal the snapshot. A change that is not breaking therefore updates the snapshot too.

After an intended change, run `scripts/ci/check-openapi.sh --update` and commit the snapshot. Severity overrides are in
[docs/api/oasdiff-levels.txt](../api/oasdiff-levels.txt). A break that the team accepts goes in
[docs/api/oasdiff-ignore.txt](../api/oasdiff-ignore.txt).

### Run Flyway repair in development only

[application.properties](../../src/main/resources/application.properties) keeps
`quarkus.flyway.repair-at-start=true` and sets `%prod.quarkus.flyway.repair-at-start=false`.

- **Production.** A bad migration stops the start. The deploy then rolls back to the previous image. A person finds the
  cause, fixes the database and runs `repair`.
- **Development.** Developers edit a new migration while they write it. Repair at start accepts the new checksum.

The image rollback does not revert the schema. Migrations still follow
[expand-and-contract](../operations/flyway-expand-and-contract.md).

## Alternatives considered

| Alternative | Why it was rejected |
|---|---|
| Keep the custom schema comparison script | Rationale not recorded; owner to fill in |
| Compare for drift only | A reviewer must then find each breaking change by hand |
| Keep repair on in production | It can hide a failed or edited migration, and the Server starts on a wrong schema |
| Turn repair off in every profile | Each edit of an unreleased migration would need a manual repair in development |

## Consequences

### Positive

- CI stops a pull request that removes a response field or makes another breaking change.
- A production start cannot silently accept a failed or edited migration.

### Negative and trade-offs

- `oasdiff` reads only the schema. It does not find a change of behavior behind the same schema.
- The `oasdiff` version and its checksum need a manual update.
- MariaDB does not roll back schema statements. A failed migration can leave a partly changed schema.
- A production start stays blocked until a person repairs the history.
- Every packaged build runs the `prod` profile by default, also outside production.
- A deployment setting such as `QUARKUS_FLYWAY_REPAIR_AT_START=true` overrides the shipped value. It must not stay set.
- The behavior of a failed start is inferred from the Flyway settings. No test runs it against a database.
