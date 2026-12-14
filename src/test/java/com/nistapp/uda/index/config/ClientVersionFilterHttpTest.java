package com.nistapp.uda.index.config;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;

/** The refusal over HTTP: browser code on another origin can read it, also when the realm and token are missing. */
@QuarkusTest
@TestProfile(ClientVersionFilterHttpTest.WebOrigin.class)
class ClientVersionFilterHttpTest {

	private static final String ORIGIN = "http://web.example.com";

	public static class WebOrigin implements QuarkusTestProfile {
		@Override
		public Map<String, String> getConfigOverrides() {
			return Map.of("quarkus.http.cors.origins", ORIGIN, "udan.realm.required", "true");
		}
	}

	@Test
	void aTooOldVersionGets400WithCorsHeaders() {
		given().header("Origin", ORIGIN).header("UDAN-SDK-Version", "0.14.1")
				.when().get("/api/search/all")
				.then().statusCode(400)
				.contentType(startsWith("application/problem+json"))
				.header("Access-Control-Allow-Origin", equalTo(ORIGIN))
				.body("type", endsWith("client-version-unsupported"))
				.body("status", equalTo(400))
				.body("minVersion", equalTo("0.15.0"))
				.body("upgradeUrl", endsWith("client-version-unsupported"));
	}
}
