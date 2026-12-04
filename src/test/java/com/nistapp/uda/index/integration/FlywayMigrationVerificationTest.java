package com.nistapp.uda.index.integration;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.EntityType;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.output.MigrateResult;
import org.flywaydb.core.api.output.ValidateResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies Flyway schema migrations ({@code V1.0.0}..{@code V1.0.9}) validate cleanly,
 * leave zero pending migrations, are idempotent on re-run, and match the Hibernate ORM
 * entity metamodel against MariaDB.
 * <p>
 * Expand-and-contract rule: all new Flyway migrations must remain backward-compatible with
 * the previous server container digest, because rolling back a container image does not
 * revert applied Flyway migrations (see {@code docs/operations/flyway-expand-and-contract.md}).
 */
@QuarkusTest
class FlywayMigrationVerificationTest {

	private static final List<String> EXPECTED_MIGRATION_VERSIONS = List.of(
			"1.0.0", "1.0.1", "1.0.2", "1.0.3", "1.0.4", "1.0.5", "1.0.6", "1.0.7", "1.0.8", "1.0.9");

	private static final List<String> EXPECTED_TABLES = List.of(
			"SequenceList", "Userclicknodes", "Sequenceuserclicknodemap", "domainpatterns",
			"index_javascript_events", "sequencevotes", "user_auth_data", "user_session_data",
			"ClickTrack", "statuses");

	private static final List<String> EXPECTED_ENTITIES = List.of(
			"SequenceList", "Userclicknodes", "SequenceVotes", "ClickTrack",
			"DomainPatterns", "JavascriptEvents", "Status", "UserAuthData", "UserSessionData");

	@Inject
	Flyway flyway;

	@Inject
	EntityManagerFactory entityManagerFactory;

	@Inject
	EntityManager em;

	@Test
	void allMigrationsAppliedAndValidateCleanly() {
		assertNotNull(flyway, "Flyway bean should be injected");

		flyway.validate();
		ValidateResult validateResult = flyway.validateWithResult();
		assertTrue(validateResult.validationSuccessful,
				"Flyway validation failed: " + validateResult.getAllErrorMessages());

		MigrationInfoService info = flyway.info();
		assertEquals(0, info.pending().length, "No pending Flyway migrations should remain after startup");

		MigrationInfo[] applied = info.applied();
		assertTrue(applied.length >= EXPECTED_MIGRATION_VERSIONS.size(),
				"Expected at least " + EXPECTED_MIGRATION_VERSIONS.size() + " applied migrations");

		Set<String> appliedVersions = Arrays.stream(applied)
				.filter(m -> m.getVersion() != null && m.getState().isApplied())
				.map(m -> m.getVersion().getVersion())
				.collect(Collectors.toSet());

		for (String expected : EXPECTED_MIGRATION_VERSIONS) {
			assertTrue(appliedVersions.contains(expected),
					"Expected Flyway migration version " + expected + " to be applied");
		}
	}

	@Test
	void flywayMigrateIsIdempotent() {
		MigrateResult migrateResult = flyway.migrate();
		assertTrue(migrateResult.success, "Re-running flyway.migrate() should succeed");
		assertEquals(0, migrateResult.migrationsExecuted,
				"Re-running flyway.migrate() after startup should execute 0 migrations");
		flyway.validate();
	}

	@Test
	void jpaEntitiesAlignWithMigratedMariaDbSchema() {
		Set<EntityType<?>> entities = entityManagerFactory.getMetamodel().getEntities();
		Set<String> entityNames = entities.stream().map(EntityType::getName).collect(Collectors.toSet());
		for (String expectedEntity : EXPECTED_ENTITIES) {
			assertTrue(entityNames.contains(expectedEntity),
					"Expected JPA entity " + expectedEntity + " in Hibernate metamodel");
		}

		QuarkusTransaction.requiringNew().run(() -> {
			@SuppressWarnings("unchecked")
			List<String> actualTables = em.createNativeQuery(
					"SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()")
					.getResultList();
			Set<String> normalizedTables = actualTables.stream().map(table -> table.toLowerCase(Locale.ROOT))
					.collect(Collectors.toSet());

			for (String expectedTable : EXPECTED_TABLES) {
				assertTrue(normalizedTables.contains(expectedTable.toLowerCase(Locale.ROOT)),
						"Expected migrated table " + expectedTable + " in MariaDB");
			}

			// Verify columns introduced by incremental migrations V1.0.1..V1.0.9
			assertColumnExists("SequenceList", "deleted");
			assertColumnExists("SequenceList", "isValid");
			assertColumnExists("SequenceList", "isIgnored");
			assertColumnExists("SequenceList", "additionalParams");
			assertColumnExists("Userclicknodes", "usersessionid");
			assertColumnExists("ClickTrack", "event_name");
			assertColumnExists("ClickTrack", "event_value");
			assertColumnExists("ClickTrack", "sequence_id");
			assertColumnExists("ClickTrack", "domain");
			assertColumnExists("statuses", "is_active");

			// Execute a real JPQL query per entity to verify column mappings against MariaDB
			for (EntityType<?> entity : entities) {
				Long count = em.createQuery("SELECT COUNT(e) FROM " + entity.getName() + " e", Long.class)
						.getSingleResult();
				assertNotNull(count, "Count query should return non-null for " + entity.getName());
			}

			// Verify V1.0.7 seeded sequenceList statuses are present
			Long statusCount = em.createQuery(
					"SELECT COUNT(s) FROM Status s WHERE s.category = :cat AND s.name IN :names", Long.class)
					.setParameter("cat", "sequenceList")
					.setParameter("names", List.of("Draft", "Published"))
					.getSingleResult();
			assertEquals(2L, statusCount, "Draft and Published statuses should be seeded by V1.0.7");
		});
	}

	private void assertColumnExists(String tableName, String columnName) {
		Number matches = (Number) em.createNativeQuery(
				"SELECT COUNT(*) FROM information_schema.COLUMNS "
						+ "WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = LOWER(:tbl) "
						+ "AND LOWER(COLUMN_NAME) = LOWER(:col)")
				.setParameter("tbl", tableName)
				.setParameter("col", columnName)
				.getSingleResult();
		assertTrue(matches != null && matches.longValue() > 0,
				"Expected column " + tableName + "." + columnName + " in migrated MariaDB schema");
	}
}
