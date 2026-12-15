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
import java.util.Map;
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

	/**
	 * Request-size limits the Server enforces whatever the proxy in front of it allows (413 above them). A
	 * deployment may lower them, never raise or remove them.
	 */
	private static final Map<String, String> BODY_SIZE_LIMITS = Map.of(
			"quarkus.http.limits.max-body-size", "10M",
			"quarkus.resteasy.gzip.max-input", "10M",
			"udan.sanitizer.max-body-size", "5M");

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

	@Test
	void bodySizeLimitsAreSetWithoutAProfilePrefix() {
		BODY_SIZE_LIMITS.forEach((key, limit) -> assertEquals(limit, SETTINGS.getProperty(key), key));
	}

	@Test
	void noProfileRaisesABodySizeLimit() throws IOException {
		Properties local = new Properties();
		try (Reader reader = Files.newBufferedReader(Path.of("src", "main", "resources", "local.properties"),
				StandardCharsets.UTF_8)) {
			local.load(reader);
		}
		for (Properties settings : List.of(SETTINGS, local)) {
			BODY_SIZE_LIMITS.forEach((key, limit) -> settings.stringPropertyNames().stream()
					.filter(name -> name.equals(key) || name.startsWith("%") && name.endsWith("." + key))
					.forEach(name -> assertTrue(bytes(settings.getProperty(name)) <= bytes(limit),
							name + "=" + settings.getProperty(name) + " is above " + limit)));
		}
	}

	/** The filter keeps its limit when the key is missing from the file. */
	@Test
	void sanitizerDefaultMatchesTheShippedLimit() throws IOException {
		String source = Files.readString(Path.of("src", "main", "java", "com", "nistapp", "uda", "index", "config",
				"XssSanitizationFilter.java"), StandardCharsets.UTF_8);
		assertTrue(source.contains("@ConfigProperty(name = \"udan.sanitizer.max-body-size\", defaultValue = \""
				+ BODY_SIZE_LIMITS.get("udan.sanitizer.max-body-size") + "\")"),
				"XssSanitizationFilter must default udan.sanitizer.max-body-size to the shipped limit");
	}

	/** A Quarkus memory size: a number with an optional K, M or G suffix. Anything else fails the test. */
	private static long bytes(String size) {
		String value = size.trim().toUpperCase(Locale.ROOT);
		long unit = switch (value.isEmpty() ? ' ' : value.charAt(value.length() - 1)) {
			case 'K' -> 1L << 10;
			case 'M' -> 1L << 20;
			case 'G' -> 1L << 30;
			default -> 1L;
		};
		String number = unit == 1L ? value : value.substring(0, value.length() - 1);
		return Long.parseLong(number) * unit;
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
