package com.nistapp.uda.index.config;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Global exception mapper that converts exceptions to RFC 9457 Problem Details
 * responses ({@code application/problem+json}).
 * <p>
 * This mapper handles:
 * <ul>
 * <li>{@link ConstraintViolationException} — Bean Validation failures
 * (400)</li>
 * <li>{@link WebApplicationException} — JAX-RS exceptions (preserves original
 * status)</li>
 * <li>{@link Exception} — All other uncaught exceptions (500)</li>
 * </ul>
 *
 * @see <a href="https://www.rfc-editor.org/rfc/rfc9457">RFC 9457 - Problem
 *      Details for HTTP APIs</a>
 */
@Provider
public class GlobalExceptionMapper implements ExceptionMapper<Exception> {

	private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionMapper.class);

	@Override
	public Response toResponse(Exception exception) {
		if (exception instanceof WebApplicationException wae) {
			return handleWebApplicationException(wae);
		}
		return handleGenericException(exception);
	}

	/**
	 * Handles JAX-RS WebApplicationExceptions, preserving the original HTTP status.
	 *
	 * @param wae the web application exception
	 * @return a response with the original status code
	 */
	private Response handleWebApplicationException(WebApplicationException wae) {
		int status = wae.getResponse().getStatus();
		return ProblemDetails.toResponse(ProblemDetails.of(
				ProblemDetails.GENERIC_TYPE,
				Response.Status.fromStatusCode(status).getReasonPhrase(),
				status,
				wae.getMessage()));
	}

	/**
	 * Handles all uncaught exceptions as Internal Server Errors.
	 *
	 * @param exception the uncaught exception
	 * @return a 500 Internal Server Error response
	 */
	private Response handleGenericException(Exception exception) {
		logger.error("Unhandled exception: {}", exception.getMessage(), exception);
		return ProblemDetails.toResponse(ProblemDetails.of(
				ProblemDetails.GENERIC_TYPE,
				"Internal Server Error",
				Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(),
				"An unexpected error occurred"));
	}

	/**
	 * Extracts the field name from a constraint violation's property path.
	 *
	 * @param violation the constraint violation
	 * @return the field name that caused the violation
	 */
	private String extractFieldName(ConstraintViolation<?> violation) {
		String path = violation.getPropertyPath().toString();
		int lastDot = path.lastIndexOf('.');
		return lastDot > 0 ? path.substring(lastDot + 1) : path;
	}
}
