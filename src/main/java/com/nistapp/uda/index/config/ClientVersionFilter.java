package com.nistapp.uda.index.config;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Applies the version rules of {@code docs/api/client-contract.md} to every {@code /api/} request: a
 * {@code UDAN-SDK-Version} below the minimum is refused, and so is, after a cut-off date, a request that has neither
 * that header nor {@code UDAN-Client}. The answer is a 400 Problem Details object.
 * <p>
 * Runs after the CORS handler (priority 300) so the 400 carries CORS headers, and before
 * {@link RequireRealmFilter} (250) and authentication (200): a caller that has to upgrade learns that first, whatever
 * else its request lacks. Preflight ({@code OPTIONS}) requests and paths outside {@code /api/} are never refused.
 */
@ApplicationScoped
public class ClientVersionFilter {

	static final int PRIORITY = 260;
	static final String PROBLEM_TYPE = "https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/"
			+ "docs/api/client-contract.md#client-version-unsupported";

	private static final String API_PREFIX = "/api/";
	/** A matrix parameter: from a semicolon to the end of its path segment. */
	private static final Pattern MATRIX_PARAMETER = Pattern.compile(";[^/]*");

	private final Clock clock;
	private final ClientIdentity clientIdentity;
	private final String minVersionText;
	private final SemanticVersion minVersion;
	private final LocalDate missingHeaderAllowedUntil;

	@Inject
	public ClientVersionFilter(Clock clock, ClientIdentity clientIdentity,
			@ConfigProperty(name = "udan.client.min-sdk-version", defaultValue = "0.15.0") String minSdkVersion,
			@ConfigProperty(name = "udan.client.missing-header-allowed-until",
					defaultValue = "2027-01-31") LocalDate missingHeaderAllowedUntil) {
		this.clock = clock;
		this.clientIdentity = clientIdentity;
		this.minVersionText = minSdkVersion.strip();
		this.minVersion = SemanticVersion.parse(minVersionText).orElseThrow(() -> new IllegalArgumentException(
				"udan.client.min-sdk-version is not a semantic version: " + minSdkVersion));
		this.missingHeaderAllowedUntil = missingHeaderAllowedUntil;
	}

	void register(@Observes Filters filters) {
		filters.register(this::handle, PRIORITY);
	}

	/** Refuses and counts the request, or passes it on; a passed request is counted by {@link LoggingFilter}. */
	void handle(RoutingContext rc) {
		String method = rc.request().method().name();
		String apiPath = apiPath(rc.request().path());
		String sdkVersion = rc.request().getHeader(ClientIdentity.SDK_VERSION_HEADER);
		String client = rc.request().getHeader(ClientIdentity.CLIENT_HEADER);
		if (apiPath == null || "OPTIONS".equals(method) || isSupported(sdkVersion, client)) {
			rc.next();
			return;
		}
		clientIdentity.countRequest(method, apiPath, sdkVersion, client);
		ProblemDetails.send(rc.response(), unsupportedProblem());
	}

	/** A version decides alone. Without one, a client name passes, and no header passes until the cut-off. */
	boolean isSupported(String sdkVersion, String client) {
		Optional<SemanticVersion> version = SemanticVersion.parse(sdkVersion);
		if (version.isPresent()) {
			return version.get().compareTo(minVersion) >= 0;
		}
		// The client contract treats an empty value, and one that is not a version, as a missing header
		if (client != null && !client.isBlank()) {
			return true;
		}
		return !LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).isAfter(missingHeaderAllowedUntil);
	}

	/**
	 * The path in the form that starts with {@code /api/}, or null when the request is not for the API. The request
	 * path arrives as the caller wrote it, and {@code //api/x}, {@code /q/../api/x}, {@code /%61pi/x} and
	 * {@code /api;a=1/x} can all reach an API resource, so those forms are resolved before the prefix test.
	 */
	static String apiPath(String rawPath) {
		if (rawPath == null) {
			return null;
		}
		if (rawPath.startsWith(API_PREFIX)) {
			return rawPath;
		}
		String resolved = resolve(percentDecode(MATRIX_PARAMETER.matcher(rawPath).replaceAll("")));
		return resolved.startsWith(API_PREFIX) ? resolved : null;
	}

	/** Removes empty and {@code .} segments and applies {@code ..}; a final slash stays. */
	private static String resolve(String path) {
		Deque<String> segments = new ArrayDeque<>();
		for (String segment : path.split("/")) {
			if ("..".equals(segment)) {
				segments.pollLast();
			} else if (!segment.isEmpty() && !".".equals(segment)) {
				segments.addLast(segment);
			}
		}
		String resolved = segments.stream().collect(Collectors.joining("/", "/", ""));
		return path.endsWith("/") && !segments.isEmpty() ? resolved + "/" : resolved;
	}

	/** Decodes each valid {@code %xx} once and keeps any other text, so no input makes it fail. */
	private static String percentDecode(String path) {
		byte[] bytes = path.getBytes(StandardCharsets.UTF_8);
		ByteArrayOutputStream decoded = new ByteArrayOutputStream(bytes.length);
		for (int i = 0; i < bytes.length; i++) {
			if (bytes[i] == '%' && i + 2 < bytes.length) {
				int high = Character.digit(bytes[i + 1], 16);
				int low = Character.digit(bytes[i + 2], 16);
				if (high >= 0 && low >= 0) {
					decoded.write(high * 16 + low);
					i += 2;
					continue;
				}
			}
			decoded.write(bytes[i]);
		}
		return decoded.toString(StandardCharsets.UTF_8);
	}

	private Map<String, Object> unsupportedProblem() {
		Map<String, Object> problem = ProblemDetails.of(PROBLEM_TYPE, "Client version unsupported", 400,
				"Upgrade the client to SDK " + minVersionText + " or later.");
		problem.put("minVersion", minVersionText);
		problem.put("upgradeUrl", PROBLEM_TYPE);
		return problem;
	}
}
