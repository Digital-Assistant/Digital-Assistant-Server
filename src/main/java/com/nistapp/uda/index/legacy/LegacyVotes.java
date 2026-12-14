package com.nistapp.uda.index.legacy;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.SequenceVotes;
import com.nistapp.uda.index.services.VoteService;
import io.quarkus.security.Authenticated;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/**
 * The deprecated vote paths, kept for callers that have not moved to {@code POST /votes} and
 * {@code DELETE /votes/{id}/{userSessionId}}. Each method only delegates to {@link VoteService}. The paths can be
 * removed from 2027-02-01; then this package goes.
 */
@Path("/votes")
@Authenticated
@Tag(name = "Votes")
@DeprecatedVotePath
public class LegacyVotes {

	@Inject
	VoteService voteService;

	/**
	 * Old path of {@code POST /votes}.
	 *
	 * @param sequenceVotes {@code sequenceid}, {@code upvote}, {@code downvote}
	 * @return the recording with its votes
	 */
	@POST
	@Path("/addVote")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public SequenceList addSequenceVote(@Valid SequenceVotes sequenceVotes) {
		return voteService.cast(sequenceVotes);
	}

	/**
	 * Old path of {@code DELETE /votes/{id}/{userSessionId}}.
	 *
	 * @param id            recording id
	 * @param userSessionId ignored: the voter is the caller from the token
	 */
	@DELETE
	@Path("/deleteVote/{id}/{userSessionId}")
	public void deleteSequenceVote(@PathParam("id") long id, @PathParam("userSessionId") String userSessionId) {
		voteService.remove(id);
	}
}
