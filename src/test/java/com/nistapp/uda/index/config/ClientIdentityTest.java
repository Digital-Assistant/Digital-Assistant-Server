package com.nistapp.uda.index.config;

import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.UriInfo;
import org.jboss.logging.MDC;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Plain JUnit: the tag values, the counter and the MDC values of the client headers. */
class ClientIdentityTest {

	private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
	private final ClientIdentity identity = new ClientIdentity(registry, List.of("udan-extension"));

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void sdkVersionIsMajorAndMinor() {
		assertEquals("0.15", identity.sdkVersionTag("0.15.0"));
		assertEquals("0.15", identity.sdkVersionTag("0.15.7-rc.1+build.5"));
		assertEquals("9.99", identity.sdkVersionTag(" 9.99.123456 "));
	}

	@Test
	void missingSdkVersionIsNone() {
		assertEquals("none", identity.sdkVersionTag(null));
		assertEquals("none", identity.sdkVersionTag(""));
		assertEquals("none", identity.sdkVersionTag("  "));
	}

	@Test
	void unparsableOrImplausibleSdkVersionIsOther() {
		for (String value : List.of("abc", "0.15", "v0.15.0", "0.015.0", "0.15.0.1", "0.15.0-", "10.0.0", "0.100.0",
				"99999999999999999999.0.0", "0.15.0-" + "a".repeat(200))) {
			assertEquals("other", identity.sdkVersionTag(value), value);
		}
	}

	@Test
	void clientIsTheFirstProduct() {
		assertEquals("udan-extension", identity.clientTag("udan-extension/2.3.0 (nightly)"));
		assertEquals("udan-extension", identity.clientTag("udan-extension"));
		assertEquals("udan-extension", identity.clientTag("udan-extension (nightly)"));
	}

	@Test
	void missingClientIsNone() {
		assertEquals("none", identity.clientTag(null));
		assertEquals("none", identity.clientTag(" "));
	}

	@Test
	void unknownClientIsOther() {
		assertEquals("other", identity.clientTag("example-client/1.0.0"));
		assertEquals("other", identity.clientTag("example-client/1.0.0 udan-extension/1.0.0"));
		assertEquals("other", identity.clientTag("UDAN-Extension/1.0.0"));
		assertEquals("other", identity.clientTag("/1.0.0"));
	}

	@Test
	void aConfiguredProductCountsByName() {
		ClientIdentity configured = new ClientIdentity(registry, List.of("udan-extension", " example-client"));
		assertEquals("example-client", configured.clientTag("example-client/1.0.0"));
	}

	@Test
	void apiRequestsAreCounted() {
		identity.countRequest("GET", "/api/search/all", "0.15.0", "udan-extension/1.0.0");
		identity.countRequest("POST", "/api/votes", "0.15.1", "udan-extension/1.0.1");
		identity.countRequest("GET", "/api/search/all", null, null);

		assertEquals(2.0, count("0.15", "udan-extension"));
		assertEquals(1.0, count("none", "none"));
		assertTrue(registry.scrape().contains("udan_client_requests_total{client=\"udan-extension\","),
				registry.scrape());
	}

	@Test
	void preflightAndOtherPathsAreNotCounted() {
		identity.countRequest("OPTIONS", "/api/votes", "0.15.0", null);
		identity.countRequest("GET", "/q/metrics", "0.15.0", null);
		identity.countRequest("GET", null, "0.15.0", null);

		assertTrue(registry.getMeters().isEmpty());
	}

	@Test
	void logValuesLoseControlCharactersAndAreCapped() {
		assertEquals("abcd", ClientIdentity.clean("a\r\nb\tc\u007f\u0085 d"));
		assertEquals("x".repeat(ClientIdentity.MAX_VALUE_LENGTH), ClientIdentity.clean("x".repeat(500)));
		assertNull(ClientIdentity.clean(null));
		assertNull(ClientIdentity.clean("\r\n"));
	}

	@Test
	void theFilterPutsBothValuesInTheMdcAndRemovesThemAfterTheRequest() throws Exception {
		LoggingFilter filter = new LoggingFilter();
		filter.clientIdentity = identity;
		ContainerRequestContext request = request(Map.of("UDAN-SDK-Version", "0.15.0", "UDAN-Client",
				"example-client/1.0.0\r\nforged line"));

		filter.filter(request);

		assertEquals("0.15.0", MDC.get(ClientIdentity.MDC_SDK_VERSION_KEY));
		assertEquals("example-client/1.0.0forged line", MDC.get(ClientIdentity.MDC_CLIENT_KEY));

		filter.filter(request, null);

		assertNull(MDC.get(ClientIdentity.MDC_SDK_VERSION_KEY));
		assertNull(MDC.get(ClientIdentity.MDC_CLIENT_KEY));
		assertNull(MDC.get("correlationId"));
		assertEquals(1.0, count("0.15", "other"));
	}

	@Test
	void aRequestWithoutTheHeadersKeepsNoEarlierValue() throws Exception {
		MDC.put(ClientIdentity.MDC_SDK_VERSION_KEY, "0.15.0");
		MDC.put(ClientIdentity.MDC_CLIENT_KEY, "example-client/1.0.0");

		new LoggingFilter().filter(request(Map.of()));

		assertNull(MDC.get(ClientIdentity.MDC_SDK_VERSION_KEY));
		assertNull(MDC.get(ClientIdentity.MDC_CLIENT_KEY));
	}

	private double count(String sdkVersion, String client) {
		return registry.get("udan.client.requests").tags("sdk_version", sdkVersion, "client", client).counter()
				.count();
	}

	/** A GET of an /api/ path with these headers; the filter uses nothing else of the request. */
	private static ContainerRequestContext request(Map<String, String> headers) {
		UriInfo uriInfo = stub(UriInfo.class, (name, args) -> URI.create("http://localhost/api/search/all"));
		return stub(ContainerRequestContext.class, (name, args) -> switch (name) {
			case "getHeaderString" -> headers.get((String) args[0]);
			case "getMethod" -> "GET";
			case "getUriInfo" -> uriInfo;
			default -> throw new UnsupportedOperationException(name);
		});
	}

	private interface Answer {
		Object to(String method, Object[] args);
	}

	private static <T> T stub(Class<T> type, Answer answer) {
		ClassLoader loader = Thread.currentThread().getContextClassLoader();
		return type.cast(Proxy.newProxyInstance(loader, new Class<?>[]{type},
				(proxy, method, args) -> answer.to(method.getName(), args)));
	}
}
