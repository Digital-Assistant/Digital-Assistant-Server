package com.nistapp.uda.index.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration matrix verifying multi-tenant {@code UDAN-Realm} enforcement, OIDC bearer
 * token validation across realms, CORS preflight responses for web and extension origins,
 * and OWASP security headers.
 */
@QuarkusTest
@TestProfile(AuthCorsMatrixTest.MatrixProfile.class)
class AuthCorsMatrixTest {

	private static final String EXTENSION_ORIGIN = "chrome-extension://lcnkfnijlogkgifbfhkcnmndhabnloco";
	private static final String WEB_ORIGIN = "https://example.com";

	/**
	 * Test profile enabling strict {@code UDAN-Realm} enforcement, explicit CORS origins/headers,
	 * and a local in-process mock OIDC server for deterministic RS256 token verification.
	 */
	public static class MatrixProfile implements QuarkusTestProfile {
		@Override
		public Map<String, String> getConfigOverrides() {
			return Map.of(
					"udan.realm.required", "true",
					"quarkus.http.cors", "true",
					"quarkus.http.cors.origins", WEB_ORIGIN + "," + EXTENSION_ORIGIN,
					"quarkus.http.cors.methods", "GET,PUT,POST,DELETE,OPTIONS,PATCH",
					"quarkus.http.cors.headers",
					"Content-Type,Authorization,X-Requested-With,x-sdk-client,udan-realm");
		}

		@Override
		public List<TestResourceEntry> testResources() {
			return List.of(new TestResourceEntry(MockOidcServerResource.class));
		}
	}

	/**
	 * Lightweight local OIDC discovery and JWKS server backed by JDK {@link HttpServer}
	 * so RS256 token validation runs without an external Keycloak container.
	 */
	public static class MockOidcServerResource implements QuarkusTestResourceLifecycleManager {

		private static final String KEY_ID = "matrix-test-key-1";
		private HttpServer server;

		@Override
		public Map<String, String> start() {
			try {
				KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
				generator.initialize(2048);
				KeyPair keyPair = generator.generateKeyPair();
				RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
				String jwksJson = buildJwksJson(publicKey);

				server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
				String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

				registerRealmEndpoints(baseUrl, "UDAN", jwksJson);
				registerRealmEndpoints(baseUrl, "UDAN-Plugin", jwksJson);
				server.start();

				String privateKeyB64 = Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
				return Map.of(
						"quarkus.oidc.auth-server-url", baseUrl + "/realms/UDAN",
						"quarkus.oidc.UDAN.auth-server-url", baseUrl + "/realms/UDAN",
						"quarkus.oidc.UDAN-Plugin.auth-server-url", baseUrl + "/realms/UDAN-Plugin",
						"quarkus.oidc.tls.verification", "none",
						"mock.oidc.base-url", baseUrl,
						"mock.oidc.private-key-b64", privateKeyB64);
			} catch (IOException | NoSuchAlgorithmException e) {
				throw new IllegalStateException("Failed to start mock OIDC server", e);
			}
		}

		@Override
		public void stop() {
			if (server != null) {
				server.stop(0);
			}
		}

		private void registerRealmEndpoints(String baseUrl, String realm, String jwksJson) {
			String issuer = baseUrl + "/realms/" + realm;
			String discovery = "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer
					+ "/protocol/openid-connect/certs\"}";
			server.createContext("/realms/" + realm + "/.well-known/openid-configuration",
					exchange -> writeJson(exchange, discovery));
			server.createContext("/realms/" + realm + "/protocol/openid-connect/certs",
					exchange -> writeJson(exchange, jwksJson));
		}

		private static void writeJson(HttpExchange exchange, String body) throws IOException {
			byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}

		private static String buildJwksJson(RSAPublicKey publicKey) {
			String n = base64UrlUnsigned(publicKey.getModulus());
			String e = base64UrlUnsigned(publicKey.getPublicExponent());
			return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"" + KEY_ID
					+ "\",\"n\":\"" + n + "\",\"e\":\"" + e + "\"}]}";
		}

		private static String base64UrlUnsigned(BigInteger value) {
			byte[] raw = value.toByteArray();
			byte[] unsigned = raw.length > 1 && raw[0] == 0 ? java.util.Arrays.copyOfRange(raw, 1, raw.length) : raw;
			return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"/api/search/all", "/api/domain", "/api/user/getsessionkey", "/api/users/me"})
	void missingRealmHeaderReturns400Never500(String path) {
		given().when().get(path)
				.then()
				.statusCode(400)
				.contentType(startsWith("application/problem+json"))
				.body("error", containsString("UDAN-Realm"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "   "})
	void blankRealmHeaderReturns400(String blankRealm) {
		given().header("UDAN-Realm", blankRealm)
				.when().get("/api/user/getsessionkey")
				.then()
				.statusCode(400)
				.body("error", containsString("UDAN-Realm"));
	}

	@ParameterizedTest
	@CsvSource({
			"UDAN, /api/search/all?domain=example.com&userSessionId=matrix",
			"UDAN, /api/domain",
			"UDAN, /api/users/me",
			"UDAN-Plugin, /api/search/all?domain=example.com&userSessionId=matrix",
			"UDAN-Plugin, /api/domain",
			"unknown-realm, /api/search/all?domain=example.com&userSessionId=matrix",
			"unknown-realm, /api/domain"
	})
	void missingTokenOnProtectedEndpointsReturns401(String realm, String path) {
		int status = given().header("UDAN-Realm", realm)
				.when().get(path)
				.statusCode();
		assertNotEquals(500, status);
		assertEquals(401, status);
	}

	@ParameterizedTest
	@CsvSource({
			"UDAN, not-a-jwt",
			"UDAN, a.b.c",
			"UDAN-Plugin, invalid.jwt.signature"
	})
	void malformedBearerTokenReturns401(String realm, String token) {
		given().header("UDAN-Realm", realm)
				.header("Authorization", "Bearer " + token)
				.when().get("/api/domain")
				.then()
				.statusCode(401);
	}

	@Test
	void expiredJwtReturns401() throws Exception {
		String baseUrl = ConfigProvider.getConfig().getValue("mock.oidc.base-url", String.class);
		String expiredJwt = signJwt(baseUrl + "/realms/UDAN", "matrix-sub-expired", "udan-extension",
				"expired-user", Instant.now().minusSeconds(300), List.of("user"));

		given().header("UDAN-Realm", "UDAN")
				.header("Authorization", "Bearer " + expiredJwt)
				.when().get("/api/domain")
				.then()
				.statusCode(401);
	}

	@ParameterizedTest
	@ValueSource(strings = {"UDAN", "UDAN-Plugin"})
	void validJwtForConfiguredRealmsReturns200(String realm) throws Exception {
		String baseUrl = ConfigProvider.getConfig().getValue("mock.oidc.base-url", String.class);
		String validJwt = signJwt(baseUrl + "/realms/" + realm, "matrix-sub-" + realm, "udan-extension",
				"matrix-user", Instant.now().plusSeconds(300), List.of("user"));

		given().header("UDAN-Realm", realm)
				.header("Authorization", "Bearer " + validJwt)
				.when().get("/api/domain")
				.then()
				.statusCode(200)
				.body(equalTo("Site is up"));

		given().header("UDAN-Realm", realm)
				.header("Authorization", "Bearer " + validJwt)
				.when().get("/api/users/me")
				.then()
				.statusCode(200)
				.body("userName", equalTo("matrix-user"));
	}

	@Test
	void validJwtWithoutUserRoleReturns403OnUsersMe() throws Exception {
		String baseUrl = ConfigProvider.getConfig().getValue("mock.oidc.base-url", String.class);
		String noRoleJwt = signJwt(baseUrl + "/realms/UDAN", "matrix-sub-norole", "udan-extension",
				"norole-user", Instant.now().plusSeconds(300), List.of());

		given().header("UDAN-Realm", "UDAN")
				.header("Authorization", "Bearer " + noRoleJwt)
				.when().get("/api/users/me")
				.then()
				.statusCode(403);
	}

	@Test
	void unknownRealmWithJwtNeverReturns500() throws Exception {
		String baseUrl = ConfigProvider.getConfig().getValue("mock.oidc.base-url", String.class);
		String unknownIssuerJwt = signJwt(baseUrl + "/realms/unknown-realm", "matrix-sub-unknown",
				"udan-extension", "unknown-user", Instant.now().plusSeconds(300), List.of("user"));

		int status = given().header("UDAN-Realm", "unknown-realm")
				.header("Authorization", "Bearer " + unknownIssuerJwt)
				.when().get("/api/domain")
				.statusCode();
		assertNotEquals(500, status);
		assertTrue(status == 401 || status == 403, "Expected 401 or 403 for unknown realm, got " + status);
	}

	@ParameterizedTest
	@CsvSource({
			WEB_ORIGIN + ", GET, /api/search/all",
			WEB_ORIGIN + ", POST, /api/clickevents/recordsequencedata",
			EXTENSION_ORIGIN + ", GET, /api/search/all",
			EXTENSION_ORIGIN + ", POST, /api/clickevents/recordsequencedata",
			EXTENSION_ORIGIN + ", GET, /api/user/getsessionkey"
	})
	void corsPreflightAllowsWebAndExtensionOrigins(String origin, String method, String path) {
		Response response = given()
				.header("Origin", origin)
				.header("Access-Control-Request-Method", method)
				.header("Access-Control-Request-Headers", "Authorization,UDAN-Realm")
				.when().options(path)
				.then()
				.statusCode(anyOf(is(200), is(204)))
				.header("Access-Control-Allow-Origin", equalTo(origin))
				.extract().response();

		String allowHeaders = response.getHeader("Access-Control-Allow-Headers");
		assertNotNull(allowHeaders, "Access-Control-Allow-Headers must be present");
		String normalized = allowHeaders.toLowerCase(Locale.ROOT);
		assertTrue(normalized.contains("authorization"), "Expected authorization in " + allowHeaders);
		assertTrue(normalized.contains("udan-realm"), "Expected udan-realm in " + allowHeaders);
	}

	@Test
	void corsPreflightRejectsDisallowedOrigin() {
		given()
				.header("Origin", "https://untrusted.invalid")
				.header("Access-Control-Request-Method", "GET")
				.header("Access-Control-Request-Headers", "Authorization,UDAN-Realm")
				.when().options("/api/search/all")
				.then()
				.statusCode(403);
	}

	@Test
	void securityHeadersArePresentOnApiResponses() throws Exception {
		given().header("UDAN-Realm", "UDAN")
				.header("Origin", WEB_ORIGIN)
				.when().get("/api/user/getsessionkey")
				.then()
				.statusCode(200)
				.header("Access-Control-Allow-Origin", equalTo(WEB_ORIGIN))
				.header("X-Content-Type-Options", equalTo("nosniff"))
				.header("X-Frame-Options", equalTo("DENY"))
				.header("X-XSS-Protection", equalTo("1; mode=block"))
				.header("Strict-Transport-Security", containsString("max-age="))
				.header("Content-Security-Policy", equalTo("default-src 'self'"))
				.header("Referrer-Policy", equalTo("strict-origin-when-cross-origin"))
				.header("Permissions-Policy", equalTo("camera=(), microphone=(), geolocation=()"));

		String baseUrl = ConfigProvider.getConfig().getValue("mock.oidc.base-url", String.class);
		String validJwt = signJwt(baseUrl + "/realms/UDAN", "matrix-sub-headers", "udan-extension",
				"headers-user", Instant.now().plusSeconds(300), List.of("user"));

		given().header("UDAN-Realm", "UDAN")
				.header("Authorization", "Bearer " + validJwt)
				.when().get("/api/domain")
				.then()
				.statusCode(200)
				.header("X-Content-Type-Options", equalTo("nosniff"))
				.header("X-Frame-Options", equalTo("DENY"))
				.header("Content-Security-Policy", equalTo("default-src 'self'"));
	}

	private static String signJwt(String issuer, String sub, String azp, String preferredUsername,
			Instant exp, List<String> roles) throws Exception {
		String headerJson = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + MockOidcServerResource.KEY_ID + "\"}";
		StringBuilder rolesJson = new StringBuilder();
		for (int i = 0; i < roles.size(); i++) {
			if (i > 0) {
				rolesJson.append(',');
			}
			rolesJson.append('"').append(roles.get(i)).append('"');
		}
		long iatSec = Instant.now().minusSeconds(10).getEpochSecond();
		long expSec = exp.getEpochSecond();
		String payloadJson = "{\"iss\":\"" + issuer + "\",\"sub\":\"" + sub + "\",\"azp\":\"" + azp
				+ "\",\"preferred_username\":\"" + preferredUsername + "\",\"iat\":" + iatSec
				+ ",\"exp\":" + expSec + ",\"realm_access\":{\"roles\":[" + rolesJson + "]}}";

		Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
		String signingInput = encoder.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
				+ "." + encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));

		String privateKeyB64 = ConfigProvider.getConfig().getValue("mock.oidc.private-key-b64", String.class);
		byte[] pkcs8 = Base64.getDecoder().decode(privateKeyB64);
		PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));

		Signature signature = Signature.getInstance("SHA256withRSA");
		signature.initSign(privateKey);
		signature.update(signingInput.getBytes(StandardCharsets.UTF_8));
		String sig = encoder.encodeToString(signature.sign());
		return signingInput + "." + sig;
	}
}
