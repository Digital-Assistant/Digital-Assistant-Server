package com.nistapp.uda.index.legacy;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.Provider;

/**
 * Adds the {@code Deprecation} (RFC 9745), {@code Sunset} (RFC 8594) and {@code Link} headers of
 * {@code docs/api/client-contract.md} to the answers of the deprecated vote paths, errors from the vote logic included.
 * An answer given before the request reaches the path, such as a 401, does not get them.
 */
@Provider
@DeprecatedVotePath
public class DeprecatedVotePathFilter implements ContainerResponseFilter {

	/** Deprecated since 2026-12-14T00:00:00Z. */
	static final String DEPRECATION = "@1797206400";
	static final String SUNSET = "Mon, 01 Feb 2027 00:00:00 GMT";
	static final String LINK = "<https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/"
			+ "docs/api/client-contract.md#deprecated-vote-paths>; rel=\"deprecation\"";

	@Override
	public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
		MultivaluedMap<String, Object> headers = responseContext.getHeaders();
		headers.putSingle("Deprecation", DEPRECATION);
		headers.putSingle("Sunset", SUNSET);
		// add, not put: a response may carry other links
		headers.add("Link", LINK);
	}
}
