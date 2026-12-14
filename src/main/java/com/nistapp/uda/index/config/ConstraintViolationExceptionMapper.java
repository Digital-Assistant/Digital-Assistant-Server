package com.nistapp.uda.index.config;

import jakarta.annotation.Priority;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Specific mapper for ConstraintViolationException to override the default
 * Quarkus mapper
 * and provide RFC 9457 Problem Details responses.
 */
@Provider
@Priority(Priorities.USER)
public class ConstraintViolationExceptionMapper implements ExceptionMapper<ConstraintViolationException> {

	@Override
	public Response toResponse(ConstraintViolationException exception) {
		Map<String, String> violations = exception.getConstraintViolations()
				.stream()
				.collect(Collectors.toMap(
						v -> extractFieldName(v),
						ConstraintViolation::getMessage,
						(existing, replacement) -> existing + "; " + replacement));

		Map<String, Object> problem = ProblemDetails.of(
				ProblemDetails.GENERIC_TYPE,
				"Constraint Violation",
				Response.Status.BAD_REQUEST.getStatusCode(),
				"Input validation failed");
		problem.put("violations", violations);

		return ProblemDetails.toResponse(problem);
	}

	private String extractFieldName(ConstraintViolation<?> violation) {
		String path = violation.getPropertyPath().toString();
		int lastDot = path.lastIndexOf('.');
		return lastDot > 0 ? path.substring(lastDot + 1) : path;
	}
}
