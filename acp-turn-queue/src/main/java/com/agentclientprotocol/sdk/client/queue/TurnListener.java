/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

/**
 * Hears when a queued turn starts and when it finishes, for a chat UI that shows whose turn is
 * running and how many wait ({@link AcpTurnQueue#waitingTurns}). Register one with
 * {@link AcpTurnQueue.Builder#listener}; both methods do nothing by default.
 *
 * <p>For one session the calls come in order: a turn's {@code turnStarted}, then its
 * {@code turnFinished}, then the next turn's {@code turnStarted}. They are made on the thread that
 * submitted the turn or delivered the previous turn's answer, never while the queue holds its
 * lock, so a listener may call the queue. A listener must return quickly and must not block: the
 * next turn is sent after it returns. An exception it throws is logged and otherwise ignored.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public interface TurnListener {

	/**
	 * Called when a turn starts: its prompt is about to be sent to the agent.
	 * @param turn the turn, in state {@link QueuedTurn.State#RUNNING}
	 */
	default void turnStarted(QueuedTurn turn) {
	}

	/**
	 * Called when a turn finishes: it was answered, failed, or was cancelled before it started.
	 * The turn's {@link QueuedTurn#response()} completes after this call, possibly after the next
	 * turn has started.
	 * @param turn the turn, in state {@link QueuedTurn.State#COMPLETED},
	 * {@link QueuedTurn.State#FAILED} or {@link QueuedTurn.State#CANCELLED}
	 */
	default void turnFinished(QueuedTurn turn) {
	}

}
