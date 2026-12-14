package com.nistapp.uda.index.legacy;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.SequenceVotes;
import com.nistapp.uda.index.services.VoteService;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The deprecated vote paths: the header values of the client contract, and delegation to {@link VoteService}. */
class LegacyVoteHeadersTest {

	private static final String LINK = "<https://github.com/Digital-Assistant/Digital-Assistant-Server/blob/master/"
			+ "docs/api/client-contract.md#deprecated-vote-paths>; rel=\"deprecation\"";

	@Test
	void addsTheContractHeaders() {
		MultivaluedMap<String, Object> headers = filtered(new MultivaluedHashMap<>());

		assertEquals(List.of("@1797206400"), headers.get("Deprecation"));
		assertEquals(List.of("Mon, 01 Feb 2027 00:00:00 GMT"), headers.get("Sunset"));
		assertEquals(List.of(LINK), headers.get("Link"));
	}

	@Test
	void theHeaderDatesAreTheContractDates() {
		assertEquals(Instant.parse("2026-12-14T00:00:00Z").getEpochSecond(),
				Long.parseLong(DeprecatedVotePathFilter.DEPRECATION.substring(1)));
		assertEquals(Instant.parse("2027-02-01T00:00:00Z"),
				ZonedDateTime.parse(DeprecatedVotePathFilter.SUNSET, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
	}

	@Test
	void keepsOtherLinks() {
		MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();
		headers.add("Link", "<https://example.org/next>; rel=\"next\"");

		assertEquals(List.of("<https://example.org/next>; rel=\"next\"", LINK), filtered(headers).get("Link"));
	}

	@Test
	void theFilterIsBoundToTheOldPathsOnly() {
		assertNotNull(DeprecatedVotePathFilter.class.getAnnotation(DeprecatedVotePath.class));
		assertNotNull(LegacyVotes.class.getAnnotation(DeprecatedVotePath.class));
	}

	@Test
	void addVoteDelegatesToTheService() {
		RecordingService service = new RecordingService();
		SequenceVotes request = new SequenceVotes();

		SequenceList result = legacy(service).addSequenceVote(request);

		assertSame(service.recording, result);
		assertEquals(List.of(request), service.calls);
	}

	@Test
	void deleteVoteDelegatesTheRecordingIdAndIgnoresTheUser() {
		RecordingService service = new RecordingService();

		legacy(service).deleteSequenceVote(7, "somebody-else");

		assertEquals(List.of(7L), service.calls);
	}

	@Test
	void serviceErrorsPassThroughUnchanged() {
		NotFoundException notFound = new NotFoundException();
		LegacyVotes legacy = legacy(new VoteService() {
			@Override
			public void remove(long sequenceId) {
				throw notFound;
			}
		});

		assertSame(notFound, assertThrows(NotFoundException.class, () -> legacy.deleteSequenceVote(7, "x")));
	}

	@Test
	void servesExactlyTheTwoOldPaths() {
		List<String> paths = Arrays.stream(LegacyVotes.class.getDeclaredMethods())
				.map(method -> method.getAnnotation(Path.class)).filter(Objects::nonNull).map(Path::value).sorted()
				.toList();

		assertEquals("/votes", LegacyVotes.class.getAnnotation(Path.class).value());
		assertEquals(List.of("/addVote", "/deleteVote/{id}/{userSessionId}"), paths);
	}

	private static LegacyVotes legacy(VoteService service) {
		LegacyVotes legacy = new LegacyVotes();
		legacy.voteService = service;
		return legacy;
	}

	/** Runs the filter on a response that has these headers. The filter reads nothing else. */
	private static MultivaluedMap<String, Object> filtered(MultivaluedMap<String, Object> headers) {
		ContainerResponseContext response = (ContainerResponseContext) Proxy.newProxyInstance(
				Thread.currentThread().getContextClassLoader(), new Class<?>[]{ContainerResponseContext.class},
				(proxy, method, args) -> {
					if ("getHeaders".equals(method.getName())) {
						return headers;
					}
					throw new UnsupportedOperationException(method.getName());
				});
		new DeprecatedVotePathFilter().filter(null, response);
		return headers;
	}

	private static final class RecordingService extends VoteService {
		private final SequenceList recording = new SequenceList();
		private final List<Object> calls = new ArrayList<>();

		@Override
		public SequenceList cast(SequenceVotes request) {
			calls.add(request);
			return recording;
		}

		@Override
		public void remove(long sequenceId) {
			calls.add(sequenceId);
		}
	}
}
