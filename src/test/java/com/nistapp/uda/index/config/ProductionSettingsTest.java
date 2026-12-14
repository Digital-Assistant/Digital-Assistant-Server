package com.nistapp.uda.index.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Checks the shipped settings in {@code src/main/resources/application.properties}. It reads the file itself, because
 * {@code src/test/resources/application.properties} hides it on the test classpath.
 */
class ProductionSettingsTest {

	private static final String REPAIR = "quarkus.flyway.repair-at-start";
	private static final String CORS_HEADERS = "quarkus.http.cors.headers";
	private static final String EXPOSED_HEADERS = "quarkus.http.cors.exposed-headers";

	private static final Properties SETTINGS = new Properties();

	@BeforeAll
	static void readShippedSettings() throws IOException {
		Path file = Path.of("src", "main", "resources", "application.properties");
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			SETTINGS.load(reader);
		}
	}

	@Test
	void productionDoesNotRepairTheSchemaHistory() {
		assertEquals("false", SETTINGS.getProperty("%prod." + REPAIR));
	}

	@Test
	void developmentStillRepairs() {
		assertEquals("true", SETTINGS.getProperty(REPAIR));
		assertNull(SETTINGS.getProperty("%dev." + REPAIR));
	}

	@Test
	void corsAllowsTheClientRequestHeadersInEveryProfile() {
		List<String> required = List.of("Content-Type", "Authorization", "X-Requested-With", "Accept",
				"X-Correlation-ID", "UDAN-Realm", "x-sdk-client", "UDAN-SDK-Version", "UDAN-Client");

		assertEveryProfileLists(CORS_HEADERS, required);
	}

	@Test
	void corsExposesTheDeprecationResponseHeaders() {
		assertEveryProfileLists(EXPOSED_HEADERS, List.of("Deprecation", "Sunset", "Link"));
	}

	/** A copy in {@code local.properties} wins over the list in {@code application.properties} and drifts from it. */
	@Test
	void localPropertiesDoesNotOverrideTheCorsHeaders() throws IOException {
		Properties local = new Properties();
		try (Reader reader = Files.newBufferedReader(Path.of("src", "main", "resources", "local.properties"),
				StandardCharsets.UTF_8)) {
			local.load(reader);
		}
		assertTrue(local.stringPropertyNames().stream().noneMatch(name -> name.endsWith(CORS_HEADERS)));
	}

	/** The unprefixed key must be set, and a profile that overrides it must not drop a name. */
	private static void assertEveryProfileLists(String key, List<String> names) {
		assertTrue(SETTINGS.containsKey(key), key + " must be set without a profile prefix");
		SETTINGS.stringPropertyNames().stream()
				.filter(name -> name.equals(key) || name.startsWith("%") && name.endsWith("." + key))
				.forEach(name -> {
					Set<String> listed = Arrays.stream(SETTINGS.getProperty(name).split(","))
							.map(header -> header.trim().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
					for (String header : names) {
						assertTrue(listed.contains(header.toLowerCase(Locale.ROOT)), name + " lacks " + header);
					}
				});
	}
}
