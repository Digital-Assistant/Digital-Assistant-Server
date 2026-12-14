package com.nistapp.uda.index.services;

import com.nistapp.uda.index.models.SequenceList;
import com.nistapp.uda.index.models.SequenceVotes;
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
 * Casts and removes votes. The read paths under {@code /votes} are in {@link Votes}.
 */
@Path("/votes")
@Authenticated
@Tag(name = "Votes")
public class VoteResource {

	@Inject
	VoteService voteService;

	/**
	 * Adds or updates the caller's vote on a recording.
	 *
	 * @param sequenceVotes {@code sequenceid}, {@code upvote}, {@code downvote}
	 * @return the recording with its votes
	 * @see VoteService#cast(SequenceVotes)
	 */
	@POST
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public SequenceList cast(@Valid SequenceVotes sequenceVotes) {
		return voteService.cast(sequenceVotes);
	}

	/**
	 * Removes the caller's vote on recording {@code id}.
	 *
	 * @param id            recording id
	 * @param userSessionId ignored: the voter is the caller from the token
	 * @see VoteService#remove(long)
	 */
	@DELETE
	@Path("/{id}/{userSessionId}")
	public void remove(@PathParam("id") long id, @PathParam("userSessionId") String userSessionId) {
		voteService.remove(id);
	}
}
