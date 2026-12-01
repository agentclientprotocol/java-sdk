/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import org.jspecify.annotations.Nullable;

/**
 * One prompt turn submitted to an {@link AcpTurnQueue}: its session and caller, its request once
 * known ({@link #request()}), where it stands ({@link #state()}), the agent's answer when it comes
 * ({@link #response()}), and a stop button ({@link #cancel()}). Safe to use from any thread.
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

		/**
		 * The prompt failed, as the client's prompt call failed, or its request could not be built;
		 * {@link #response()} holds the error.
		 */
		FAILED,

		/**
		 * Cancelled before it started, by {@link #cancel()}, {@link AcpTurnQueue#cancelAll} or
		 * {@link AcpTurnQueue#close()}; it was never sent.
		 */
		CANCELLED

	}

	private final AcpTurnQueue queue;

	private final String sessionId;

	private final @Nullable AcpCaller caller;

	/** Who submitted the turn, found on the submitting thread; the prompt is sent as them. */
	private final @Nullable AcpIdentity submitter;

	/** Builds the request when the turn starts; for a turn submitted with its request, returns it. */
	private final Supplier<PromptRequest> requestAtStart;

	private final AcpTurnQueue.Lane lane;

	private final CancellationSignal stop = new CancellationSignal();

	private final TurnFuture response = new TurnFuture();

	/** The request: set at submit, or when the turn starts for the supplier form. */
	private volatile @Nullable PromptRequest request;

	/** Written under the queue's lock; read anywhere. */
	private volatile State state = State.WAITING;

	/** Whether the stop signal has been claimed; guarded by the queue's lock. */
	private boolean stopRequested;

	private QueuedTurn(AcpTurnQueue queue, AcpTurnQueue.Lane lane, String sessionId, @Nullable AcpCaller caller,
			@Nullable PromptRequest request, Supplier<PromptRequest> requestAtStart, @Nullable AcpIdentity submitter) {
		this.queue = queue;
		this.lane = lane;
		this.sessionId = sessionId;
		this.caller = caller;
		this.submitter = submitter;
		this.request = request;
		this.requestAtStart = requestAtStart;
	}

	/** A turn submitted with its request. */
	static QueuedTurn of(AcpTurnQueue queue, AcpTurnQueue.Lane lane, PromptRequest request,
			@Nullable AcpIdentity submitter) {
		return new QueuedTurn(queue, lane, request.sessionId(), AcpCaller.fromMeta(request.meta()).orElse(null),
				request, () -> request, submitter);
	}

	/** A turn whose request is built when it starts. */
	static QueuedTurn later(AcpTurnQueue queue, AcpTurnQueue.Lane lane, String sessionId, @Nullable AcpCaller caller,
			Supplier<PromptRequest> requestAtStart, @Nullable AcpIdentity submitter) {
		return new QueuedTurn(queue, lane, sessionId, caller, null, requestAtStart, submitter);
	}

	/**
	 * The prompt request, as it is sent, {@code _meta} included: the queue never merges, rewrites
	 * or drops it. For a turn submitted with its request ({@link AcpTurnQueue#submit(PromptRequest)})
	 * it is that very object, present from the start. For a turn whose request is built when it
	 * starts ({@link AcpTurnQueue#submit(String, AcpCaller, Supplier)}) it is empty while the turn
	 * waits, and present from the moment the turn starts, before
	 * {@link TurnListener#turnStarted} is called; it stays empty if the turn was cancelled before it
	 * started or its supplier failed.
	 * @return the request, or empty while it is not built yet
	 */
	public Optional<PromptRequest> request() {
		return Optional.ofNullable(this.request);
	}

	/**
	 * The session the turn is for.
	 * @return the session id
	 */
	public String sessionId() {
		return this.sessionId;
	}

	/**
	 * The person the turn is for, known from submit on, for display. For a turn submitted with its
	 * request it is the request's caller, read from its {@code _meta} as {@link AcpCaller#fromMeta}
	 * reads it. For a turn whose request is built when it starts it is the caller given to
	 * {@code submit}. Either way the caller that reaches the agent is the one the sent request
	 * carries in its {@code _meta}; this value does not change it, and does not change when the
	 * request is built.
	 * @return the caller, or empty when none is known
	 */
	public Optional<AcpCaller> caller() {
		return Optional.ofNullable(this.caller);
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
	 * {@code AcpAsyncClient.prompt} fails, or with the supplier's exception, or an
	 * {@link IllegalStateException}, when the request could not be built; and with a
	 * {@link java.util.concurrent.CancellationException} when the turn is cancelled before it
	 * started.
	 *
	 * <p>It completes on the thread that delivered the agent's answer, or on the thread that
	 * cancelled the turn, so a dependent stage that blocks should use the {@code *Async} methods.
	 * It completes before {@link TurnListener#turnFinished} is called for the turn, and before the
	 * session's next turn starts: a dependent stage registered before then runs first, so turn N's
	 * end is seen before turn N+1's start.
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

	/**
	 * The request to send: the submitted one, or the one the supplier builds now, which must not
	 * be null and must be for this turn's session. Called once, by the thread that starts the turn.
	 */
	PromptRequest buildRequest() {
		PromptRequest built = this.request;
		if (built != null) {
			return built;
		}
		@Nullable PromptRequest supplied = this.requestAtStart.get();
		if (supplied == null) {
			throw new IllegalStateException("The request supplier for session " + this.sessionId + " returned null");
		}
		if (!this.sessionId.equals(supplied.sessionId())) {
			throw new IllegalStateException("The request supplier for session " + this.sessionId
					+ " built a request for session " + supplied.sessionId());
		}
		this.request = supplied;
		return supplied;
	}

	@Nullable AcpIdentity submitter() {
		return this.submitter;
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
