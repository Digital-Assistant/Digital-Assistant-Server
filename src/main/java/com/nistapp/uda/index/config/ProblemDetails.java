package com.nistapp.uda.index.config;

import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonObject;
import jakarta.ws.rs.core.Response;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds the <a href="https://www.rfc-editor.org/rfc/rfc9457">RFC 9457</a> Problem Details errors of
 * {@code docs/api/client-contract.md}, for JAX-RS exception mappers and for Quarkus HTTP filters such as
 * {@link RequireRealmFilter}.
 */
final class ProblemDetails {

	static final String MEDIA_TYPE = "application/problem+json";
	/** For a problem that callers do not have to recognize. */
	static final String GENERIC_TYPE = "https://tools.ietf.org/html/rfc7807";

	private ProblemDetails() {
	}

	/**
	 * The members that every problem carries, in a mutable map: add further members to it.
	 *
	 * @param type   a URI that identifies the kind of problem
	 * @param title  a short summary
	 * @param status the HTTP status code; the response takes its status from this member
	 * @param detail an explanation of this occurrence
	 */
	static Map<String, Object> of(String type, String title, int status, String detail) {
		Map<String, Object> problem = new LinkedHashMap<>();
		problem.put("type", type);
		problem.put("title", title);
		problem.put("status", status);
		problem.put("detail", detail);
		problem.put("timestamp", Instant.now().toString());
		return problem;
	}

	/** The problem as a JAX-RS response. */
	static Response toResponse(Map<String, Object> problem) {
		return Response.status((int) problem.get("status")).type(MEDIA_TYPE).entity(problem).build();
	}

	/** Ends a Vert.x response with the problem, for code that runs before JAX-RS. */
	static void send(HttpServerResponse response, Map<String, Object> problem) {
		response.setStatusCode((int) problem.get("status"))
				.putHeader("Content-Type", MEDIA_TYPE)
				.end(new JsonObject(problem).encode());
	}
}
