/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;

/**
 * One prompt turn submitted to an {@link AcpTurnQueue}: its request, exactly as submitted, where it
 * stands ({@link #state()}), the agent's answer when it comes ({@link #response()}), and a stop
 * button ({@link #cancel()}). Safe to use from any thread.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public final class QueuedTurn {

	/** Where a turn stands. A turn moves forward only: waiting, running, then one of the three ends. */
	public enum State {

		/** Submitted, waiting for the session's earlier turns to finish; nothing sent yet. */
		WAITING,

		/** Its prompt has been sent (or is being sent) and the agent has not answered yet. */
		RUNNING,

		/** The agent answered; {@link #response()} holds the answer, whatever its stop reason. */
		COMPLETED,

		/** The prompt failed, as the client's prompt call failed; {@link #response()} holds the error. */
		FAILED,

		/**
		 * Cancelled before it started, by {@link #cancel()}, {@link AcpTurnQueue#cancelAll} or
		 * {@link AcpTurnQueue#close()}; it was never sent.
		 */
		CANCELLED

	}

	private final AcpTurnQueue queue;

	private final PromptRequest request;

	private final AcpTurnQueue.Lane lane;

	private final CancellationSignal stop = new CancellationSignal();

	private final TurnFuture response = new TurnFuture();

	/** Written under the queue's lock; read anywhere. */
	private volatile State state = State.WAITING;

	/** Whether the stop signal has been claimed; guarded by the queue's lock. */
	private boolean stopRequested;

	QueuedTurn(AcpTurnQueue queue, PromptRequest request, AcpTurnQueue.Lane lane) {
		this.queue = queue;
		this.request = request;
		this.lane = lane;
	}

	/**
	 * The prompt request, the same object that was submitted and that is sent, {@code _meta}
	 * included: the queue never merges, rewrites or drops it.
	 * @return the request
	 */
	public PromptRequest request() {
		return this.request;
	}

	/**
	 * The session the turn is for.
	 * @return the request's session id
	 */
	public String sessionId() {
		return this.request.sessionId();
	}

	/**
	 * The person the turn is for, read from the request's {@code _meta} as
	 * {@link AcpCaller#fromMeta} reads it.
	 * @return the caller, or empty when the request names none
	 */
	public Optional<AcpCaller> caller() {
		return AcpCaller.fromMeta(this.request.meta());
	}

	/**
	 * Where the turn stands now.
	 * @return the state
	 */
	public State state() {
		return this.state;
	}

	/**
	 * The agent's answer. It completes with the {@code PromptResponse} when the agent answers,
	 * whatever the stop reason ({@code cancelled} after {@link #cancel()} on a running turn);
	 * exceptionally with the client's error when the prompt fails, as
	 * {@code AcpAsyncClient.prompt} fails; and with a
	 * {@link java.util.concurrent.CancellationException} when the turn is cancelled before it
	 * started.
	 *
	 * <p>It completes on the thread that delivered the agent's answer, or on the thread that
	 * cancelled the turn, so a dependent stage that blocks should use the {@code *Async} methods.
	 * From a sync client's thread, {@code response().join()} waits for the answer. Cancelling this
	 * future is the same as {@link #cancel()}, except that the future then completes cancelled at
	 * once and a running turn's answer is not kept.
	 * @return the future answer
	 */
	public CompletableFuture<PromptResponse> response() {
		return this.response;
	}

	/**
	 * Stops this turn. A waiting turn is taken out of the queue and never sent: nothing goes to
	 * the agent, its state becomes {@link State#CANCELLED} and {@link #response()} completes with
	 * a {@link java.util.concurrent.CancellationException}. A running turn is stopped as
	 * {@code AcpAsyncClient.prompt(request, CancellationSignal)} stops one: the client sends
	 * {@code session/cancel} for the session, and the turn ends when the agent answers, normally
	 * with stop reason {@code cancelled}; the next turn starts only then.
	 * @return {@code true} if this call removed the waiting turn or asked the running turn to stop;
	 * {@code false} if the turn had already finished or been asked to stop
	 */
	public boolean cancel() {
		return this.queue.cancel(this);
	}

	@Override
	public String toString() {
		return "QueuedTurn[session=" + sessionId() + ", caller="
				+ caller().map(AcpCaller::id).orElse("none") + ", state=" + this.state + "]";
	}

	AcpTurnQueue.Lane lane() {
		return this.lane;
	}

	CancellationSignal stop() {
		return this.stop;
	}

	CompletableFuture<PromptResponse> future() {
		return this.response;
	}

	void state(State state) {
		this.state = state;
	}

	/** Claims the stop signal once; call under the queue's lock. */
	boolean claimStop() {
		if (this.stopRequested) {
			return false;
		}
		this.stopRequested = true;
		return true;
	}

	/** The answer; cancelling it cancels the turn. */
	private final class TurnFuture extends CompletableFuture<PromptResponse> {

		@Override
		public boolean cancel(boolean mayInterruptIfRunning) {
			boolean cancelled = super.cancel(mayInterruptIfRunning);
			if (cancelled) {
				QueuedTurn.this.cancel();
			}
			return cancelled;
		}

	}

}
