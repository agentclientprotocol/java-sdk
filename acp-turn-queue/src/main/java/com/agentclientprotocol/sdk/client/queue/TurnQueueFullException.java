/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.concurrent.RejectedExecutionException;

/**
 * Thrown by {@link AcpTurnQueue#submit} when a session already has as many turns waiting as the
 * queue allows ({@link AcpTurnQueue.Builder#maxWaitingTurns}). Nothing was queued or sent; the
 * application can tell the person to try again once a turn has finished.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class TurnQueueFullException extends RejectedExecutionException {

	private static final long serialVersionUID = 1L;

	private final String sessionId;

	private final int maxWaitingTurns;

	/**
	 * Creates the exception for a session whose waiting turns are at the limit.
	 * @param sessionId the session the turn was for
	 * @param maxWaitingTurns the queue's limit of waiting turns per session
	 */
	public TurnQueueFullException(String sessionId, int maxWaitingTurns) {
		super("Session " + sessionId + " already has " + maxWaitingTurns
				+ " prompt turn(s) waiting, the most the queue allows");
		this.sessionId = sessionId;
		this.maxWaitingTurns = maxWaitingTurns;
	}

	/**
	 * The session the refused turn was for.
	 * @return the session id
	 */
	public String getSessionId() {
		return this.sessionId;
	}

	/**
	 * The queue's limit of waiting turns per session.
	 * @return the limit
	 */
	public int getMaxWaitingTurns() {
		return this.maxWaitingTurns;
	}

}
