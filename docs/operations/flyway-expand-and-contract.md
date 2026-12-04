# Flyway expand-and-contract migration rule

Database migrations in `src/main/resources/db/migration/` must stay backward-compatible with the previous server
image digest.
Rolling back a container image digest does not revert applied Flyway migrations on MariaDB.

## Why rollbacks require forward compatibility

The server runs Flyway on startup (`quarkus.flyway.migrate-at-start=true` in
`src/main/resources/application.properties`).
When a deployment fails, operators redeploy the previous image digest from `image-digest`.
That previous image starts against the database schema that the newer image already migrated.
If a migration drops a column, renames a table, or tightens a constraint, the rolled-back image fails SQL queries.

This diagram shows how expand-and-contract keeps image rollbacks safe across releases.

```mermaid
flowchart LR
    A["1. Expand schema<br/>Add nullable column or table"] --> B["2. Deploy image<br/>Dual-write, tolerate nulls"]
    B --> C{"Rollback needed?"}
    C -- yes --> D["Redeploy previous digest<br/>Schema stays compatible"]
    C -- no --> E["3. Contract schema<br/>Drop old column in later release"]
```

## How expand-and-contract works

Split breaking schema changes across at least two releases:

1. **Expand the schema.** Add new tables, indexes, or nullable columns in a new `V<VERSION>__<Description>.sql` file.
2. **Deploy compatible server code.** Write to both old and new locations, and handle null values from older rows.
3. **Confirm rollback safety.** Verify the previous image digest still reads and writes without SQL errors.
4. **Contract in a later release.** Remove unused columns, constraints, or tables only after no running image uses them.

## Migration safety rules

- **Never edit applied migrations.** Flyway validates checksums for `V1.0.0` through `V1.0.9` and every later file.
- **Avoid destructive statements in expand migrations.** Do not drop columns, rename columns, or add `NOT NULL`
  without a default.
- **Verify entities against the migrated schema.** Run `FlywayMigrationVerificationTest` before merging a migration
  change.
- **Keep migrations idempotent where possible.** Guard additive `ALTER TABLE` statements when MariaDB supports
  `IF NOT EXISTS`.

## Verification

`src/test/java/com/nistapp/uda/index/integration/FlywayMigrationVerificationTest.java` checks three invariants at
startup:

- `flyway.validate()` passes with zero checksum or missing-script errors.
- `flyway.info().pending()` is empty after startup migrations finish.
- Every JPA entity in Hibernate ORM maps to existing tables and columns in MariaDB.

## Related pages

- [ADR 0001: Flyway for schema migrations](../adr/0001-flyway-for-schema-migrations.md)
- [Deployment notes](../deployment-notes.md)
- [Contributing guide](../../CONTRIBUTING.md)
