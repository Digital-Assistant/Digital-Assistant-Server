package com.nistapp.uda.index.services;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.SequenceVotes;
import com.nistapp.uda.index.repository.SequenceListDAO;
import com.nistapp.uda.index.repository.SequenceVotesDAO;
import com.nistapp.uda.index.users.CurrentUser;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;

import java.util.List;

/**
 * Casts and removes the caller's votes on recordings. {@link VoteResource} and the deprecated paths in the
 * {@code legacy} package both use it, so the two path sets behave the same.
 */
@ApplicationScoped
public class VoteService {

	@Inject
	SequenceVotesDAO sequenceVotesDAO;

	@Inject
	SequenceListDAO sequenceListDAO;

	@Inject
	CurrentUser currentUser;

	/**
	 * Adds or updates the caller's vote on a recording. A request {@code usersessionid} is ignored: the voter is the
	 * caller from the token.
	 *
	 * @param request {@code sequenceid}, {@code upvote}, {@code downvote}
	 * @return the recording with its votes
	 * @throws BadRequestException when the recording id is missing
	 * @throws NotFoundException   when no recording has that id
	 */
	@Transactional
	public SequenceList cast(SequenceVotes request) {
		if (request == null || request.getSequenceid() == null) {
			throw new BadRequestException("sequenceid is required");
		}
		Long sequenceId = request.getSequenceid();
		// count, not findById: loading the recording now would cache its vote set before the vote below is written
		if (sequenceListDAO.count("id", sequenceId) == 0) {
			throw new NotFoundException();
		}
		List<SequenceVotes> own = sequenceVotesDAO.findAllBySequenceIdAndOwners(sequenceId, currentUser.ownerKeys());
		SequenceVotes vote;
		if (own.isEmpty()) {
			vote = new SequenceVotes();
			vote.setSequenceid(sequenceId);
			vote.setUsersessionid(currentUser.ownerKey());
		} else {
			vote = own.get(0);
		}
		vote.setUpvote(request.getUpvote());
		vote.setDownvote(request.getDownvote());
		sequenceVotesDAO.persist(vote);
		return sequenceListDAO.findById(sequenceId);
	}

	/**
	 * Removes the caller's vote on a recording. Nobody else's vote changes.
	 *
	 * @param sequenceId recording id
	 * @throws NotFoundException when the caller has no vote on that recording
	 */
	@Transactional
	public void remove(long sequenceId) {
		List<SequenceVotes> own = sequenceVotesDAO.findAllBySequenceIdAndOwners(sequenceId, currentUser.ownerKeys());
		if (own.isEmpty()) {
			throw new NotFoundException();
		}
		own.forEach(sequenceVotesDAO::delete);
	}
}
