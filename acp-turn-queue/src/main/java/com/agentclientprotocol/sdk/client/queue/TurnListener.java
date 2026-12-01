/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import org.jspecify.annotations.Nullable;

/**
 * Hears when a queued turn starts and when it finishes, for a chat UI that shows whose turn is
 * running and how many wait ({@link AcpTurnQueue#waitingTurns}). Register one with
 * {@link AcpTurnQueue.Builder#listener}; both methods do nothing by default.
 *
 * <p>For one session the calls come in order: a turn's {@code turnStarted}, then its
 * {@code turnFinished}, then the next turn's {@code turnStarted}. A turn's
 * {@link QueuedTurn#response()} completes just before its {@code turnFinished}, and the next turn
 * starts only after {@code turnFinished} returns, so a chat UI can show each turn's message from
 * {@code turnStarted} and its end from {@code turnFinished} without ordering them itself. The calls
 * are made on the thread that submitted the turn or delivered the previous turn's answer, never
 * while the queue holds its lock, so a listener may call the queue; a turn it submits for the same
 * session waits behind the one finishing. A listener must return quickly and must not block: the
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
	 * Called when a turn finishes: it was answered, failed, or was cancelled before it started. The
	 * turn's {@link QueuedTurn#response()} has completed, with {@code response} or {@code error},
	 * and the session's next turn has not started. Exactly one of {@code response} and
	 * {@code error} is non-null. A turn that was never sent, because it was cancelled while it
	 * waited or its request could not be built, has no {@link QueuedTurn#request()}.
	 * @param turn the turn, in state {@link QueuedTurn.State#COMPLETED},
	 * {@link QueuedTurn.State#FAILED} or {@link QueuedTurn.State#CANCELLED}
	 * @param response the agent's answer, whatever its stop reason, for a
	 * {@link QueuedTurn.State#COMPLETED} turn; null otherwise
	 * @param error what the turn failed with, as its response completed with: the client's error
	 * or the request supplier's for a {@link QueuedTurn.State#FAILED} turn, a
	 * {@link java.util.concurrent.CancellationException} for a
	 * {@link QueuedTurn.State#CANCELLED} one; null for a completed turn
	 */
	default void turnFinished(QueuedTurn turn, @Nullable PromptResponse response, @Nullable Throwable error) {
	}

}
