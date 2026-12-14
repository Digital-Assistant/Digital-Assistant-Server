package com.nistapp.uda.index.services;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.SequenceVotes;
import com.nistapp.uda.index.repository.SequenceListDAO;
import com.nistapp.uda.index.repository.SequenceVotesDAO;
import com.nistapp.uda.index.users.CurrentUser;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The vote logic without a database: the repositories and the caller are stand-ins. */
class VoteServiceTest {

	private static final long RECORDING = 7;

	private final SequenceList recording = new SequenceList();
	private final List<SequenceVotes> stored = new ArrayList<>();
	private final List<SequenceVotes> persisted = new ArrayList<>();
	private final List<SequenceVotes> deleted = new ArrayList<>();

	@Test
	void aVoteWithoutARecordingIdIsRefused() {
		VoteService service = service(1);

		assertThrows(BadRequestException.class, () -> service.cast(null));
		assertThrows(BadRequestException.class, () -> service.cast(new SequenceVotes()));
		assertEquals(List.of(), persisted);
	}

	@Test
	void aVoteOnAnUnknownRecordingIsNotFound() {
		VoteService service = service(0);

		assertThrows(NotFoundException.class, () -> service.cast(vote(1, 0)));
		assertEquals(List.of(), persisted);
	}

	@Test
	void aFirstVoteBelongsToTheCallerNotToTheRequestUser() {
		SequenceVotes request = vote(1, 0);
		request.setUsersessionid("somebody-else");

		assertSame(recording, service(1).cast(request));

		assertEquals(1, persisted.size());
		SequenceVotes saved = persisted.get(0);
		assertEquals(RECORDING, saved.getSequenceid());
		assertEquals("caller", saved.getUsersessionid());
		assertEquals(1, saved.getUpvote());
		assertEquals(0, saved.getDownvote());
	}

	@Test
	void votingAgainChangesTheSameVote() {
		SequenceVotes own = vote(1, 0);
		stored.add(own);

		service(1).cast(vote(0, 1));

		assertEquals(List.of(own), persisted);
		assertEquals(0, own.getUpvote());
		assertEquals(1, own.getDownvote());
	}

	@Test
	void removingWithoutAVoteIsNotFound() {
		VoteService service = service(1);

		assertThrows(NotFoundException.class, () -> service.remove(RECORDING));
		assertEquals(List.of(), deleted);
	}

	@Test
	void removingDeletesTheCallersVotes() {
		stored.add(vote(1, 0));
		stored.add(vote(0, 1));

		service(1).remove(RECORDING);

		assertEquals(stored, deleted);
	}

	private static SequenceVotes vote(int up, int down) {
		SequenceVotes vote = new SequenceVotes();
		vote.setSequenceid(RECORDING);
		vote.setUpvote(up);
		vote.setDownvote(down);
		return vote;
	}

	/** A service over one recording that exists {@code recordings} times and holds the caller's {@link #stored} votes. */
	private VoteService service(long recordings) {
		VoteService service = new VoteService();
		service.currentUser = new CurrentUser() {
			@Override
			public String ownerKey() {
				return "caller";
			}

			@Override
			public List<String> ownerKeys() {
				return List.of("caller");
			}
		};
		service.sequenceListDAO = new SequenceListDAO() {
			@Override
			public long count(String query, Object... params) {
				return recordings;
			}

			@Override
			public SequenceList findById(Long id) {
				return recording;
			}
		};
		service.sequenceVotesDAO = new SequenceVotesDAO() {
			@Override
			public List<SequenceVotes> findAllBySequenceIdAndOwners(Long sequenceId, List<String> owners) {
				assertEquals(RECORDING, sequenceId);
				assertEquals(List.of("caller"), owners);
				return stored;
			}

			@Override
			public void persist(SequenceVotes vote) {
				persisted.add(vote);
			}

			@Override
			public void delete(SequenceVotes vote) {
				deleted.add(vote);
			}
		};
		return service;
	}
}
