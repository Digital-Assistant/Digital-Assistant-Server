package com.nistapp.uda.index.services;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.security.oidc.Claim;
import io.quarkus.test.security.oidc.OidcSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/**
 * Contract tests for the /votes endpoints.
 * Validates authentication, response codes, and content types.
 * The cast and remove paths exist twice: the current ones and the deprecated ones.
 */
@QuarkusTest
public class VotesResourceTest {

	private static final String CAST = "/api/votes";
	private static final String OLD_CAST = "/api/votes/addVote";
	private static final String REMOVE = "/api/votes/{id}/{userSessionId}";
	private static final String OLD_REMOVE = "/api/votes/deleteVote/{id}/{userSessionId}";

	// ----- Authentication Tests -----

	@Test
	void testGetVotesByIdRequiresAuth() {
		given()
				.when().get("/api/votes/1")
				.then()
				.statusCode(401);
	}

	@Test
	void testGetVotesByIdAndSessionRequiresAuth() {
		given()
				.when().get("/api/votes/1/test-session")
				.then()
				.statusCode(401);
	}

	@ParameterizedTest
	@ValueSource(strings = {CAST, OLD_CAST})
	void testAddVoteRequiresAuth(String path) {
		given()
				.contentType(ContentType.JSON)
				.body("{\"sequenceid\":1,\"usersessionid\":\"test\",\"upvote\":1,\"downvote\":0}")
				.when().post(path)
				.then()
				.statusCode(401);
	}

	@ParameterizedTest
	@ValueSource(strings = {REMOVE, OLD_REMOVE})
	void testDeleteVoteRequiresAuth(String path) {
		given()
				.when().delete(path, 1, "test-session")
				.then()
				.statusCode(401);
	}

	// ----- Authenticated Tests -----

	@Test
	@TestSecurity(user = "testUser", roles = {"user"})
	void testGetVotesByIdReturnsJson() {
		given()
				.when().get("/api/votes/999999")
				.then()
				.statusCode(200)
				.contentType(ContentType.JSON)
				.body("$", hasSize(greaterThanOrEqualTo(0)));
	}

	@Test
	@TestSecurity(user = "testUser", roles = {"user"})
	@OidcSecurity(claims = {@Claim(key = "azp", value = "backend-service"), @Claim(key = "sub", value = "kc-sub-t")})
	void testGetVotesByIdAndSessionReturnsNullForUnknown() {
		given()
				.when().get("/api/votes/999999/nonexistent-session")
				.then()
				.statusCode(anyOf(is(200), is(204)));
	}

	@Test
	@TestSecurity(user = "testUser", roles = {"user"})
	@OidcSecurity(claims = {@Claim(key = "azp", value = "backend-service"), @Claim(key = "sub", value = "kc-sub-t")})
	void testNewPathsRefuseBadInputWithoutDeprecationHeaders() {
		notDeprecated(cast(CAST, "{\"upvote\":1,\"downvote\":0}").statusCode(400));
		notDeprecated(cast(CAST, "{\"sequenceid\":999999999,\"upvote\":1,\"downvote\":0}").statusCode(404));
		notDeprecated(given().when().delete(REMOVE, 999999999, "x").then().statusCode(404));
	}

	@Test
	@TestSecurity(user = "testUser", roles = {"user"})
	@OidcSecurity(claims = {@Claim(key = "azp", value = "backend-service"), @Claim(key = "sub", value = "kc-sub-t")})
	void testOldPathsSendDeprecationHeadersOnErrors() {
		deprecated(cast(OLD_CAST, "{\"upvote\":1,\"downvote\":0}").statusCode(400));
		deprecated(cast(OLD_CAST, "{\"sequenceid\":999999999,\"upvote\":1,\"downvote\":0}").statusCode(404));
		deprecated(given().when().delete(OLD_REMOVE, 999999999, "x").then().statusCode(404));
	}

	private static ValidatableResponse cast(String path, String body) {
		return given().contentType(ContentType.JSON).body(body).when().post(path).then();
	}

	private static void deprecated(ValidatableResponse response) {
		response.header("Deprecation", "@1797206400")
				.header("Sunset", "Mon, 01 Feb 2027 00:00:00 GMT")
				.header("Link", endsWith("#deprecated-vote-paths>; rel=\"deprecation\""));
	}

	private static void notDeprecated(ValidatableResponse response) {
		response.header("Deprecation", nullValue())
				.header("Sunset", nullValue())
				.header("Link", nullValue());
	}
}
