package com.nistapp.uda.index.services;

import com.nistapp.uda.index.models.SequenceVotes;
import com.nistapp.uda.index.repository.SequenceVotesDAO;
import com.nistapp.uda.index.users.CurrentUser;
import io.quarkus.security.Authenticated;

import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

/**
 * Reads votes. Casting and removing a vote are in {@link VoteResource}.
 */
@Path("/votes")
@Authenticated
public class Votes {

	@Inject
	EntityManager em;

	@Inject
	SequenceVotesDAO sequenceVotesDAO;

	@Inject
	CurrentUser currentUser;

	/**
	 * Get sequence votes by sequence ID
	 *
	 * @param id
	 * @return
	 */
	@GET
	@Path("/{id}")
	@Produces(MediaType.APPLICATION_JSON)
	public List<SequenceVotes> getSequenceVotes(@PathParam("id") long id) {
		TypedQuery<SequenceVotes> query = em.createQuery("select sqv from SequenceVotes sqv where sqv.sequenceid=:id",
				SequenceVotes.class);
		query.setParameter("id", id);
		return query.getResultList();
	}

	/**
	 * The caller's own vote on a recording. The path's user value is ignored (kept so old clients work): the voter
	 * is the caller from the token.
	 *
	 * @param id            recording id
	 * @param userSessionId ignored
	 * @return the caller's vote, or nothing (204) when the caller has not voted
	 */
	@GET
	@Path("/{id}/{userSessionId}")
	@Produces(MediaType.APPLICATION_JSON)
	public SequenceVotes getSequenceVotes(@PathParam("id") Long id,
			@PathParam("userSessionId") String userSessionId) {
		List<SequenceVotes> own = sequenceVotesDAO.findAllBySequenceIdAndOwners(id, currentUser.ownerKeys());
		return own.isEmpty() ? null : own.get(0);
	}
}
