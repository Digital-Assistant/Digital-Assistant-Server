package com.nistapp.uda.index.config;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.MDC;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns the two client headers of {@code docs/api/client-contract.md} into log values (MDC) and into the counter
 * {@code udan_client_requests_total{sdk_version, client}}.
 * <p>
 * Callers send any text they like, so every tag value comes from a bounded set. {@link LoggingFilter} counts the
 * requests that reach JAX-RS. A filter that answers a request before that calls {@link #countRequest} itself.
 */
@ApplicationScoped
public class ClientIdentity {

	public static final String SDK_VERSION_HEADER = "UDAN-SDK-Version";
	public static final String CLIENT_HEADER = "UDAN-Client";

	static final String MDC_SDK_VERSION_KEY = "udanSdkVersion";
	static final String MDC_CLIENT_KEY = "udanClient";
	static final int MAX_VALUE_LENGTH = 100;

	private static final String REQUEST_COUNTER = "udan.client.requests";
	private static final String NONE = "none";
	private static final String OTHER = "other";
	// With no leading zeros, a digit limit is a range limit: 0.0 to 9.99, so at most 1000 versions.
	private static final int MAX_MAJOR_DIGITS = 1;
	private static final int MAX_MINOR_DIGITS = 2;
	/**
	 * The expression that Semantic Versioning 2.0.0 suggests; run only on values up to the length cap. The groups are
	 * major, minor, patch and pre-release.
	 */
	static final Pattern SEMVER = Pattern.compile("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
			+ "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
			+ "(?:\\+[0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*)?");
	/** Ends the first product of {@code UDAN-Client}: its version, or a space or comment when it has none. */
	private static final Pattern PRODUCT_END = Pattern.compile("[/ \t(]");

	private final MeterRegistry registry;
	private final Set<String> knownProducts;

	@Inject
	public ClientIdentity(MeterRegistry registry,
			@ConfigProperty(name = "udan.client.known-products", defaultValue = "udan-extension") List<String> knownProducts) {
		this.registry = registry;
		this.knownProducts = knownProducts.stream().map(String::strip).collect(Collectors.toUnmodifiableSet());
	}

	/** Counts one request. Paths outside {@code /api/} and preflight ({@code OPTIONS}) requests are not counted. */
	public void countRequest(String method, String path, String sdkVersion, String client) {
		if (path == null || !path.startsWith("/api/") || "OPTIONS".equals(method)) {
			return;
		}
		registry.counter(REQUEST_COUNTER, "sdk_version", sdkVersionTag(sdkVersion), "client", clientTag(client))
				.increment();
	}

	/** {@code major.minor} of a semantic version, {@code none} for no header, {@code other} for anything else. */
	String sdkVersionTag(String header) {
		if (header == null || header.isBlank()) {
			return NONE;
		}
		String value = header.strip();
		if (value.length() > MAX_VALUE_LENGTH) {
			return OTHER;
		}
		Matcher version = SEMVER.matcher(value);
		if (!version.matches() || version.group(1).length() > MAX_MAJOR_DIGITS
				|| version.group(2).length() > MAX_MINOR_DIGITS) {
			return OTHER;
		}
		return version.group(1) + "." + version.group(2);
	}

	/** The first product name if it is a known one, {@code none} for no header, else {@code other}. */
	String clientTag(String header) {
		if (header == null || header.isBlank()) {
			return NONE;
		}
		String product = PRODUCT_END.split(header.strip(), 2)[0];
		return knownProducts.contains(product) ? product : OTHER;
	}

	/** Puts both header values into the MDC. A header that is missing leaves no entry. */
	static void putMdc(String sdkVersion, String client) {
		putOrRemove(MDC_SDK_VERSION_KEY, clean(sdkVersion));
		putOrRemove(MDC_CLIENT_KEY, clean(client));
	}

	static void removeMdc() {
		MDC.remove(MDC_SDK_VERSION_KEY);
		MDC.remove(MDC_CLIENT_KEY);
	}

	/** Drops control characters and line separators and caps the length; null when nothing is left. */
	static String clean(String value) {
		if (value == null) {
			return null;
		}
		StringBuilder cleaned = new StringBuilder();
		for (int i = 0; i < value.length() && cleaned.length() < MAX_VALUE_LENGTH; i++) {
			char c = value.charAt(i);
			int type = Character.getType(c);
			if (!Character.isISOControl(c) && type != Character.LINE_SEPARATOR
					&& type != Character.PARAGRAPH_SEPARATOR) {
				cleaned.append(c);
			}
		}
		return cleaned.isEmpty() ? null : cleaned.toString();
	}

	private static void putOrRemove(String key, String value) {
		if (value == null) {
			MDC.remove(key);
		} else {
			MDC.put(key, value);
		}
	}
}
