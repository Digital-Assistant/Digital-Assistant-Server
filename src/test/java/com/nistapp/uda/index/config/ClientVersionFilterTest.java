package com.nistapp.uda.index.config;

import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plain JUnit: the version rules, the two sides of the cut-off date, the refusal body and its count. */
class ClientVersionFilterTest {

	private static final LocalDate CUT_OFF = LocalDate.parse("2027-01-31");
	private static final String LAST_ALLOWED_INSTANT = "2027-01-31T23:59:59.999Z";
	private static final String FIRST_REFUSED_INSTANT = "2027-02-01T00:00:00Z";

	private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
	private final ClientIdentity identity = new ClientIdentity(registry, List.of("udan-extension"));
	private final ClientVersionFilter before = filterAt(LAST_ALLOWED_INSTANT);
	private final ClientVersionFilter after = filterAt(FIRST_REFUSED_INSTANT);

	@Test
	void aTooOldVersionIsAlwaysRefused() {
		for (String version : List.of("0.14.1", "0.14.99", "0.9.0", "0.0.1", "0.15.0-rc.1", "0.15.0-0",
				"0.15.0-alpha+build.1")) {
			assertFalse(before.isSupported(version, null), version);
			assertFalse(before.isSupported(version, "udan-extension/1.0.0"), version);
			assertFalse(after.isSupported(version, "udan-extension/1.0.0"), version);
		}
	}

	@Test
	void aLongTooOldVersionIsRefused() {
		for (String version : List.of("0.14.1+" + "a".repeat(200), "0.15.0-" + "a.".repeat(5000) + "a",
				"0.14.1-rc.1+" + "b.".repeat(5000) + "b")) {
			assertFalse(before.isSupported(version, null));
			assertFalse(after.isSupported(version, "udan-extension/1.0.0"));
		}
	}

	@Test
	void theMinimumAndNewerVersionsPass() {
		for (String version : List.of("0.15.0", " 0.15.0 ", "0.15.0+build.5", "0.15.1", "0.15.1-rc.1", "0.16.0",
				"0.100.0", "1.0.0", "10.0.0", "99999999999999999999.0.0")) {
			assertTrue(before.isSupported(version, null), version);
			assertTrue(after.isSupported(version, null), version);
		}
	}

	@Test
	void aClientNameAloneAlwaysPasses() {
		assertTrue(before.isSupported(null, "example-client/1.0.0"));
		assertTrue(after.isSupported(null, "example-client/1.0.0"));
		assertTrue(after.isSupported("", "anything"));
	}

	@Test
	void noHeaderPassesThroughTheCutOffDate() {
		assertTrue(before.isSupported(null, null));
		assertTrue(before.isSupported(" ", " "));
	}

	@Test
	void noHeaderIsRefusedFromTheNextDay() {
		assertFalse(after.isSupported(null, null));
		assertFalse(after.isSupported(" ", " "));
	}

	@Test
	void theCutOffIsAUtcDateWhateverTheZoneOfTheClock() {
		Clock ahead = Clock.fixed(Instant.parse(LAST_ALLOWED_INSTANT), ZoneId.of("Pacific/Kiritimati"));
		Clock behind = Clock.fixed(Instant.parse(FIRST_REFUSED_INSTANT), ZoneId.of("Pacific/Pago_Pago"));

		assertTrue(new ClientVersionFilter(ahead, identity, "0.15.0", CUT_OFF).isSupported(null, null));
		assertFalse(new ClientVersionFilter(behind, identity, "0.15.0", CUT_OFF).isSupported(null, null));
	}

	@Test
	void aRunningFilterSwitchesWhenTheClockPassesTheDate() {
		Instant[] now = {Instant.parse(LAST_ALLOWED_INSTANT)};
		Clock moving = new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return now[0];
			}
		};
		ClientVersionFilter filter = new ClientVersionFilter(moving, identity, "0.15.0", CUT_OFF);
		assertTrue(filter.isSupported(null, null));

		now[0] = Instant.parse(FIRST_REFUSED_INSTANT);

		assertFalse(filter.isSupported(null, null));
	}

	/** The client contract treats a value that is not a semantic version as a missing header. */
	@Test
	void aValueThatIsNotAVersionCountsAsNoHeader() {
		for (String value : List.of("abc", "0.14", "v0.14.1", "0.014.1", "0.14.1.2", "0.14.1, 0.15.0", "0.14.1-",
				"0.14.1+", "0.14.1-01", "0.14.1-a..b", "0.14.1+a+b", "0.14.1-" + "a.".repeat(5000))) {
			assertTrue(before.isSupported(value, null), value);
			assertFalse(after.isSupported(value, null), value);
			assertTrue(after.isSupported(value, "example-client/1.0.0"), value);
		}
	}

	@Test
	void versionsFollowSemanticPrecedence() {
		List<String> ascending = List.of("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
				"1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "2.0.0", "2.1.0", "2.1.1", "2.9.0", "2.10.0");
		for (int i = 1; i < ascending.size(); i++) {
			SemanticVersion lower = SemanticVersion.parse(ascending.get(i - 1)).orElseThrow();
			SemanticVersion higher = SemanticVersion.parse(ascending.get(i)).orElseThrow();
			assertTrue(lower.compareTo(higher) < 0, lower + " < " + higher);
			assertTrue(higher.compareTo(lower) > 0, higher + " > " + lower);
		}
		assertEquals(0, SemanticVersion.parse("1.0.0+a").orElseThrow()
				.compareTo(SemanticVersion.parse("1.0.0+b").orElseThrow()));
	}

	@Test
	void onlyApiPathsAreChecked() {
		for (String path : List.of("/api/search/all", "/api/", "//api/search/all", "/api//search", "/./api/votes",
				"/q/../api/votes", "/q/%2e%2e/api/votes", "/%61pi/votes", "/%2Fapi/votes", "/api;a=1/votes",
				"/q/..;a=1/api/votes", "/api/../q/health")) {
			assertTrue(ClientVersionFilter.apiPath(path) != null, path);
			assertTrue(ClientVersionFilter.apiPath(path).startsWith("/api/"), path);
		}
		for (String path : List.of("/", "", "*", "/api", "/apis/votes", "/API/votes", "/q/health", "/q/metrics",
				"/q/api/votes", "/%2561pi/votes", "/%zz/%4")) {
			assertNull(ClientVersionFilter.apiPath(path), path);
		}
		assertNull(ClientVersionFilter.apiPath(null));
	}

	@Test
	void theRefusalIsProblemDetailsWithTheMinimumAndTheUpgradeUrl() {
		Exchange exchange = new Exchange(HttpMethod.GET, "/api/search/all",
				Map.of("UDAN-SDK-Version", "0.14.1"));

		before.handle(exchange.context());

		assertFalse(exchange.passed);
		assertEquals(400, exchange.status);
		assertEquals("application/problem+json", exchange.responseHeaders.get("Content-Type"));
		JsonObject body = new JsonObject(exchange.body);
		String url = "https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/docs/api/"
				+ "client-contract.md#client-version-unsupported";
		assertEquals(url, body.getString("type"));
		assertEquals("Client version unsupported", body.getString("title"));
		assertEquals(400, body.getInteger("status"));
		assertEquals("Upgrade the client to SDK 0.15.0 or later.", body.getString("detail"));
		assertEquals("0.15.0", body.getString("minVersion"));
		assertEquals(url, body.getString("upgradeUrl"));
	}

	@Test
	void aRefusedRequestIsCounted() {
		before.handle(new Exchange(HttpMethod.GET, "/api/search/all",
				Map.of("UDAN-SDK-Version", "0.14.1", "UDAN-Client", "udan-extension/1.0.0")).context());
		after.handle(new Exchange(HttpMethod.POST, "//api/votes", Map.of()).context());

		assertEquals(1.0, count("0.14", "udan-extension"));
		assertEquals(1.0, count("none", "none"));
	}

	@Test
	void aPassedRequestIsLeftForTheLoggingFilterToCount() {
		Exchange exchange = new Exchange(HttpMethod.GET, "/api/search/all", Map.of("UDAN-SDK-Version", "0.15.0"));

		after.handle(exchange.context());

		assertPassed(exchange);
	}

	@Test
	void preflightIsNeverRefused() {
		for (Map<String, String> headers : List.of(Map.<String, String>of(), Map.of("UDAN-SDK-Version", "0.14.1"))) {
			Exchange exchange = new Exchange(HttpMethod.OPTIONS, "/api/votes", headers);

			after.handle(exchange.context());

			assertPassed(exchange);
		}
	}

	@Test
	void pathsOutsideTheApiAreNeverRefused() {
		for (Map<String, String> headers : List.of(Map.<String, String>of(), Map.of("UDAN-SDK-Version", "0.14.1"))) {
			Exchange exchange = new Exchange(HttpMethod.GET, "/q/health/live", headers);

			after.handle(exchange.context());

			assertPassed(exchange);
		}
	}

	@Test
	void aMinimumThatIsNotAVersionStopsTheStart() {
		Clock clock = Clock.systemUTC();

		assertThrows(IllegalArgumentException.class, () -> new ClientVersionFilter(clock, identity, "0.15", CUT_OFF));
	}

	/** Reads the files itself, because the test classpath has its own {@code application.properties}. */
	@Test
	void theShippedSettingsSetTheMinimumAndTheDate() throws IOException {
		Properties settings = new Properties();
		try (Reader reader = Files.newBufferedReader(
				Path.of("src", "main", "resources", "application.properties"), StandardCharsets.UTF_8)) {
			settings.load(reader);
		}

		assertEquals("0.15.0", settings.getProperty("udan.client.min-sdk-version"));
		assertEquals("2027-01-31", settings.getProperty("udan.client.missing-header-allowed-until"));
		assertEquals("9999-12-31", settings.getProperty("%test.udan.client.missing-header-allowed-until"));
	}

	private ClientVersionFilter filterAt(String instant) {
		return new ClientVersionFilter(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC), identity, "0.15.0",
				CUT_OFF);
	}

	private double count(String sdkVersion, String client) {
		return registry.get("udan.client.requests").tags("sdk_version", sdkVersion, "client", client).counter()
				.count();
	}

	private void assertPassed(Exchange exchange) {
		assertTrue(exchange.passed);
		assertNull(exchange.body);
		assertTrue(registry.getMeters().isEmpty());
	}

	/** One request and what the filter did with it; the stubs have only what the filter uses. */
	private static final class Exchange {

		private final HttpMethod method;
		private final String path;
		private final Map<String, String> requestHeaders;
		final Map<String, String> responseHeaders = new HashMap<>();
		boolean passed;
		int status;
		String body;

		Exchange(HttpMethod method, String path, Map<String, String> requestHeaders) {
			this.method = method;
			this.path = path;
			this.requestHeaders = requestHeaders;
		}

		RoutingContext context() {
			HttpServerRequest request = stub(HttpServerRequest.class, (proxy, name, args) -> switch (name) {
				case "method" -> method;
				case "path" -> path;
				case "getHeader" -> requestHeaders.get(args[0].toString());
				default -> throw new UnsupportedOperationException(name);
			});
			HttpServerResponse response = stub(HttpServerResponse.class, (proxy, name, args) -> {
				switch (name) {
					case "setStatusCode" -> status = (Integer) args[0];
					case "putHeader" -> responseHeaders.put(args[0].toString(), args[1].toString());
					case "end" -> {
						body = (String) args[0];
						return null;
					}
					default -> throw new UnsupportedOperationException(name);
				}
				return proxy;
			});
			return stub(RoutingContext.class, (proxy, name, args) -> switch (name) {
				case "request" -> request;
				case "response" -> response;
				case "next" -> {
					passed = true;
					yield null;
				}
				default -> throw new UnsupportedOperationException(name);
			});
		}

		private interface Answer {
			Object to(Object proxy, String method, Object[] args);
		}

		private static <T> T stub(Class<T> type, Answer answer) {
			ClassLoader loader = Thread.currentThread().getContextClassLoader();
			return type.cast(Proxy.newProxyInstance(loader, new Class<?>[]{type},
					(proxy, method, args) -> answer.to(proxy, method.getName(), args)));
		}
	}
}
