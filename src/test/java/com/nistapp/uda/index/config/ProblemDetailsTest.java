package com.nistapp.uda.index.config;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.NotBlank;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The error bodies of {@code docs/api/client-contract.md}; needs no database and no running server. */
class ProblemDetailsTest {

	private static final String PROBLEM_JSON = "application/problem+json";

	static class Named {
		@NotBlank(message = "must not be blank")
		String name = "";
	}

	@Test
	void webApplicationExceptionKeepsItsStatus() {
		GlobalExceptionMapper mapper = new GlobalExceptionMapper();

		assertProblem(mapper.toResponse(new NotFoundException("No such recording")), 404, "Not Found",
				"No such recording");
	}

	@Test
	void webApplicationExceptionWithoutMessageStillHasADetail() {
		GlobalExceptionMapper mapper = new GlobalExceptionMapper();

		assertProblem(mapper.toResponse(new WebApplicationException(Response.Status.BAD_REQUEST)), 400, "Bad Request",
				"HTTP 400 Bad Request");
	}

	@Test
	void unexpectedExceptionIsAGeneric500() {
		GlobalExceptionMapper mapper = new GlobalExceptionMapper();

		assertProblem(mapper.toResponse(new IllegalStateException("internal secret")), 500, "Internal Server Error",
				"An unexpected error occurred");
	}

	@Test
	void constraintViolationListsTheFields() {
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			ConstraintViolationException exception = new ConstraintViolationException(
					factory.getValidator().validate(new Named()));

			Map<?, ?> problem = assertProblem(new ConstraintViolationExceptionMapper().toResponse(exception), 400,
					"Constraint Violation", "Input validation failed");

			assertEquals(Map.of("name", "must not be blank"), problem.get("violations"));
		}
	}

	@Test
	void missingRealmIsAProblemThatKeepsTheErrorMember() {
		RequireRealmFilter filter = new RequireRealmFilter();
		filter.required = true;
		Filters filters = new Filters();
		filter.register(filters);
		Map<String, Object> sent = new HashMap<>();

		filters.getFilters().get(0).getHandler().handle(requestWithoutRealm(sent));

		assertEquals(400, sent.get("status"));
		assertEquals(PROBLEM_JSON, sent.get("Content-Type"));
		JsonObject body = new JsonObject((String) sent.get("body"));
		assertNotNull(body.getString("type"));
		assertEquals("Bad Request", body.getString("title"));
		assertEquals(400, body.getInteger("status"));
		assertEquals("UDAN-Realm header is required", body.getString("detail"));
		assertEquals("UDAN-Realm header is required", body.getString("error"));
		assertNotNull(body.getString("timestamp"));
	}

	@Test
	void sendEscapesValues() {
		String detail = "a \"quoted\" \\ value\nwith a new line, </script> and \u0001";
		Map<String, Object> problem = ProblemDetails.of("about:blank", "Bad Request", 400, detail);
		Map<String, Object> sent = new HashMap<>();

		ProblemDetails.send(recordingResponse(sent), problem);

		assertEquals(detail, new JsonObject((String) sent.get("body")).getString("detail"));
	}

	private static Map<?, ?> assertProblem(Response response, int status, String title, String detail) {
		assertEquals(status, response.getStatus());
		assertEquals(PROBLEM_JSON, response.getMediaType().toString());
		Map<?, ?> problem = (Map<?, ?>) response.getEntity();
		assertNotNull(problem.get("type"));
		assertEquals(title, problem.get("title"));
		assertEquals(status, problem.get("status"));
		assertEquals(detail, problem.get("detail"));
		assertNotNull(problem.get("timestamp"));
		return problem;
	}

	/** A {@code GET /api/domain} without headers, whose response is written into {@code sent}. */
	private static RoutingContext requestWithoutRealm(Map<String, Object> sent) {
		HttpServerRequest request = stub(HttpServerRequest.class, (name, args) -> switch (name) {
			case "method" -> HttpMethod.GET;
			case "path" -> "/api/domain";
			default -> null;
		});
		HttpServerResponse response = recordingResponse(sent);
		return stub(RoutingContext.class, (name, args) -> switch (name) {
			case "request" -> request;
			case "response" -> response;
			default -> throw new AssertionError("The request must stop here, but the filter called " + name);
		});
	}

	private static HttpServerResponse recordingResponse(Map<String, Object> sent) {
		HttpServerResponse[] response = new HttpServerResponse[1];
		response[0] = stub(HttpServerResponse.class, (name, args) -> {
			switch (name) {
				case "setStatusCode" -> sent.put("status", args[0]);
				case "putHeader" -> sent.put(args[0].toString(), args[1].toString());
				case "end" -> {
					sent.put("body", args[0]);
					return null;
				}
				default -> throw new AssertionError("Unexpected call: " + name);
			}
			return response[0];
		});
		return response[0];
	}

	private interface Call {
		Object apply(String method, Object[] args);
	}

	private static <T> T stub(Class<T> type, Call call) {
		return type.cast(Proxy.newProxyInstance(Thread.currentThread().getContextClassLoader(), new Class<?>[]{type},
				(proxy, method, args) -> call.apply(method.getName(), args)));
	}
}
