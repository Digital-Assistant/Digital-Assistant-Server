package com.nistapp.uda.index.integration;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.Userclicknodes;
import com.nistapp.uda.index.utils.SequenceListStatus;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.security.oidc.Claim;
import io.quarkus.test.security.oidc.OidcSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.hibernate.search.mapper.orm.mapping.SearchMapping;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration tests exercising the recording, Elasticsearch indexing,
 * search, voting, update, and deletion lifecycle against real MariaDB and
 * Elasticsearch services.
 */
@QuarkusTest
class SequenceSearchLifecycleTest {

	private static final String LEGACY_USER = "lifecycle-legacy-user";
	private static final String PKCE_SUB = "lifecycle-pkce-sub";
	private static final int SEARCH_POLL_ATTEMPTS = 15;
	private static final long SEARCH_POLL_INTERVAL_MS = 200L;

	@Inject
	EntityManager em;

	@Inject
	SearchMapping searchMapping;

	@Inject
	SequenceListStatus sequenceListStatus;

	private final List<Long> createdSequenceIds = new ArrayList<>();
	private final List<Long> createdNodeIds = new ArrayList<>();

	@AfterEach
	void cleanUpTestData() {
		if (createdSequenceIds.isEmpty() && createdNodeIds.isEmpty()) {
			return;
		}
		QuarkusTransaction.requiringNew().run(() -> {
			if (!createdSequenceIds.isEmpty()) {
				em.createQuery("DELETE FROM SequenceVotes v WHERE v.sequenceid IN :ids")
						.setParameter("ids", createdSequenceIds).executeUpdate();
			}
			for (Long nodeId : createdNodeIds) {
				Userclicknodes node = em.find(Userclicknodes.class, nodeId);
				if (node != null) {
					node.setSequenceList(null);
					em.flush();
					em.remove(node);
				}
			}
			for (Long seqId : createdSequenceIds) {
				SequenceList seq = em.find(SequenceList.class, seqId);
				if (seq != null) {
					em.remove(seq);
				}
			}
		});
		createdNodeIds.clear();
		createdSequenceIds.clear();
		searchMapping.scope(SequenceList.class).workspace().refresh();
	}

	@Test
	@TestSecurity(user = LEGACY_USER)
	@OidcSecurity(claims = {@Claim(key = "azp", value = "backend-service"),
			@Claim(key = "sub", value = "kc-sub-lifecycle-legacy")})
	void recordingWithoutValidAndIgnoredFlagsIsSavedAsSearchable() {
		String domain = "flags-default-" + UUID.randomUUID() + ".example.test";
		Number seqIdNumber = given().contentType(ContentType.JSON)
				.body(Map.of(
						"name", "Flags default recording " + UUID.randomUUID(),
						"domain", domain,
						"userclicknodesSet", List.of()))
				.when().post("/api/clickevents/recordsequencedata")
				.then().statusCode(200)
				.body("isValid", equalTo(1))
				.body("isIgnored", equalTo(0))
				.extract().path("id");
		createdSequenceIds.add(seqIdNumber.longValue());
	}

	@Test
	@TestSecurity(user = LEGACY_USER)
	@OidcSecurity(claims = {@Claim(key = "azp", value = "backend-service"),
			@Claim(key = "sub", value = "kc-sub-lifecycle-legacy")})
	void fullSequenceSearchVoteUpdateDeleteLifecycle() throws InterruptedException {
		String domain = "lifecycle-" + UUID.randomUUID() + ".example.test";
		String sessionId = "lifecycle-session-" + UUID.randomUUID();
		String initialName = "Lifecycle initial recording " + UUID.randomUUID();
		String updatedName = "Lifecycle published recording " + UUID.randomUUID();
		Integer publishedStatusId = sequenceListStatus.getPublishedStatusId();

		// 1. Create a click node and save a recording sequence via REST
		Number nodeIdNumber = given().contentType(ContentType.JSON)
				.body(Map.of("sessionid", sessionId, "domain", domain, "urlpath", "/checkout",
						"clickednodename", "Submit Order", "clickedpath", "#submit-btn", "html5", 1,
						"objectdata", "{\"tag\":\"button\"}"))
				.when().post("/api/clickevents/clickednode")
				.then().statusCode(200)
				.extract().path("id");
		long nodeId = nodeIdNumber.longValue();
		createdNodeIds.add(nodeId);

		Map<String, Object> createPayload = Map.of(
				"name", initialName,
				"domain", domain,
				"isValid", 1,
				"isIgnored", 0,
				"userclicknodelist", String.valueOf(nodeId),
				"userclicknodesSet", List.of(Map.of("id", nodeId)),
				"additionalParams", Map.of("enableStatus", "1"));

		Number seqIdNumber = given().contentType(ContentType.JSON)
				.body(createPayload)
				.when().post("/api/clickevents/recordsequencedata")
				.then().statusCode(200)
				.body("name", equalTo(initialName))
				.body("domain", equalTo(domain))
				.body("usersessionid", equalTo(LEGACY_USER))
				.extract().path("id");
		long seqId = seqIdNumber.longValue();
		createdSequenceIds.add(seqId);

		// 2. Trigger reindex and poll GET /api/search/all until indexed in Elasticsearch
		given().when().post("/api/sequence/reindex/" + seqId)
				.then().statusCode(200)
				.body("success", equalTo(true));
		searchMapping.scope(SequenceList.class).workspace().refresh();

		boolean found = pollSearchContains(domain, sessionId, initialName, seqId);
		assertTrue(found, "Created sequence should appear in GET /api/search/all");

		// 3. Vote on the sequence and update its status to Published; assert persisted state
		given().contentType(ContentType.JSON)
				.body(Map.of("sequenceid", seqId, "upvote", 1, "downvote", 0))
				.when().post("/api/votes/addVote")
				.then().statusCode(200)
				.body("upVoteCount", equalTo(1))
				.body("downVoteCount", equalTo(0));

		given().when().get("/api/votes/" + seqId + "/" + sessionId)
				.then().statusCode(200)
				.body("upvote", equalTo(1))
				.body("downvote", equalTo(0));

		given().contentType(ContentType.JSON)
				.body(Map.of(
						"id", seqId,
						"name", updatedName,
						"additionalParams", Map.of("status", publishedStatusId.toString())))
				.when().post("/api/sequence/update")
				.then().statusCode(200)
				.body("name", equalTo(updatedName));

		SequenceList persisted = QuarkusTransaction.requiringNew()
				.call(() -> em.find(SequenceList.class, seqId));
		assertNotNull(persisted);
		assertEquals(updatedName, persisted.getName());
		assertEquals(publishedStatusId.toString(), persisted.getAdditionalParams().get("status"));
		assertEquals(1, persisted.getUpVoteCount());

		given().queryParam("domain", domain)
				.when().get("/api/search/" + seqId)
				.then().statusCode(200)
				.body("id", equalTo((int) seqId))
				.body("name", equalTo(updatedName))
				.body("upVoteCount", equalTo(1));

		// 4. Delete the sequence and verify it is marked deleted and removed from search results
		given().contentType(ContentType.JSON)
				.body(Map.of("id", seqId))
				.when().post("/api/clickevents/sequence/delete")
				.then().statusCode(200)
				.body("deleted", equalTo(1));

		SequenceList deletedRow = QuarkusTransaction.requiringNew()
				.call(() -> em.find(SequenceList.class, seqId));
		assertNotNull(deletedRow);
		assertEquals(1, deletedRow.getDeleted());

		searchMapping.scope(SequenceList.class).workspace().refresh();

		given().queryParam("domain", domain)
				.queryParam("userSessionId", sessionId)
				.when().get("/api/search/all")
				.then().statusCode(200)
				.body("id", not(hasItem((int) seqId)));
	}

	@Test
	@TestSecurity(user = "pkce-lifecycle-user")
	@OidcSecurity(claims = {@Claim(key = "azp", value = "udan-extension"), @Claim(key = "sub", value = PKCE_SUB)})
	void pkceCallerDraftToPublishedLifecycle() throws InterruptedException {
		String domain = "pkce-lifecycle-" + UUID.randomUUID() + ".example.test";
		String sessionId = "pkce-session-" + UUID.randomUUID();
		String name = "PKCE lifecycle sequence " + UUID.randomUUID();
		Integer draftStatusId = sequenceListStatus.getDraftStatusId();
		Integer publishedStatusId = sequenceListStatus.getPublishedStatusId();

		Number seqIdNumber = given().contentType(ContentType.JSON)
				.body(Map.of(
						"name", name,
						"domain", domain,
						"isValid", 1,
						"isIgnored", 0,
						"userclicknodesSet", List.of(),
						"additionalParams", Map.of("enableStatus", "1")))
				.when().post("/api/clickevents/recordsequencedata")
				.then().statusCode(200)
				.body("additionalParams.status", equalTo(draftStatusId.toString()))
				.extract().path("id");
		long seqId = seqIdNumber.longValue();
		createdSequenceIds.add(seqId);

		searchMapping.scope(SequenceList.class).workspace().refresh();
		assertTrue(pollSearchContains(domain, sessionId, name, seqId),
				"Owner should see their draft recording in search/all");

		given().contentType(ContentType.JSON)
				.body(Map.of("id", seqId, "additionalParams", Map.of("status", publishedStatusId.toString())))
				.when().post("/api/sequence/update")
				.then().statusCode(200);

		given().contentType(ContentType.JSON)
				.body(Map.of("id", seqId))
				.when().post("/api/clickevents/sequence/delete")
				.then().statusCode(200)
				.body("deleted", equalTo(1));

		searchMapping.scope(SequenceList.class).workspace().refresh();
		given().queryParam("domain", domain)
				.queryParam("userSessionId", sessionId)
				.when().get("/api/search/withPermissions")
				.then().statusCode(200)
				.body("id", not(hasItem((int) seqId)));
	}

	private boolean pollSearchContains(String domain, String sessionId, String query, long expectedId)
			throws InterruptedException {
		for (int attempt = 0; attempt < SEARCH_POLL_ATTEMPTS; attempt++) {
			List<Number> ids = given().queryParam("domain", domain)
					.queryParam("userSessionId", sessionId)
					.queryParam("query", query)
					.when().get("/api/search/all")
					.then().statusCode(200)
					.extract().path("id");
			if (ids != null && ids.stream().anyMatch(id -> id.longValue() == expectedId)) {
				return true;
			}
			searchMapping.scope(SequenceList.class).workspace().refresh();
			Thread.sleep(SEARCH_POLL_INTERVAL_MS);
		}
		return false;
	}
}
