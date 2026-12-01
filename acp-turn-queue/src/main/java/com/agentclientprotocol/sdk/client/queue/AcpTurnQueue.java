/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.util.Assert;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * Queues prompt turns per ACP session over one client, so that a prompt sent while its session is
 * busy waits for the turn before it instead of being refused. Use it when several people share
 * one session, as in an application that runs its agent in process and lets each of its users
 * prompt the same conversation: ACP allows one prompt at a time per session, and an agent refuses
 * a second one with {@code -32600}.
 *
 * <pre>{@code
 * AcpTurnQueue turns = AcpTurnQueue.create(client);     // an AcpSyncClient or AcpAsyncClient
 *
 * QueuedTurn bobs = turns.submit(new PromptRequest(sessionId, prompt, bob.addToMeta(null)));
 * QueuedTurn alices = turns.submit(new PromptRequest(sessionId, other, alice.addToMeta(null)));
 * PromptResponse answer = alices.response().join();     // runs after Bob's turn has ended
 * }</pre>
 *
 * <p><b>Order.</b> The turns of one session run one at a time, in the order they were submitted:
 * the next one is sent when the agent has answered the one before, which is when ACP lets the
 * client send it. Turns of different sessions do not wait for each other. The queue starts no
 * thread: it sends each prompt through {@link AcpAsyncClient#prompt(PromptRequest,
 * CancellationSignal)} and starts the next turn from the thread that delivers the answer. When a
 * turn ends, its {@link QueuedTurn#response()} completes first, then
 * {@link TurnListener#turnFinished} is called, and only then does the session's next turn start;
 * so whatever a response's callbacks or the listener do for turn N happens before turn N+1
 * starts, even for a turn they submit themselves.
 *
 * <p><b>Who a turn is sent as.</b> A turn is sent as the user who submitted it, however long it
 * waited and whichever thread finally sends it. {@code submit} finds that user on the submitting
 * thread, as the client would for a call sent there and then ({@link
 * AcpAsyncClient#currentIdentity()}: the identity the thread runs for, else what the client's
 * {@link com.agentclientprotocol.sdk.identity.AcpIdentityCapture} reads from the thread, such as
 * Spring's {@code SecurityContextHolder}), and the prompt is sent as that user
 * ({@link AcpIdentityContext#runAs}). A turn submitted for no one is sent for no one: the client
 * then reads no capture on the thread that sends it, so a turn never borrows the user of the
 * thread that delivered the previous answer. An application without a capture submits as a user
 * with {@code AcpIdentityContext.runAs(identity, () -> queue.submit(request))}.
 *
 * <p><b>Requests.</b> Each turn is sent as the very {@code PromptRequest} that was submitted. Its
 * {@code _meta}, and with it the turn's {@link AcpCaller}, reaches the agent unchanged, so every
 * turn keeps its own declared caller however long it waited. A prompt that should reflect what happened
 * while it waited is submitted as a supplier instead, {@link #submit(String, AcpCaller, Supplier)},
 * and built when its turn starts; the request it builds is sent just as unchanged.
 *
 * <p><b>Bound.</b> At most {@link Builder#maxWaitingTurns} turns wait per session, besides the
 * running one; {@code submit} refuses one more with {@link TurnQueueFullException}.
 *
 * <p><b>Stopping.</b> {@link QueuedTurn#cancel()} takes a waiting turn out without sending
 * anything, and stops a running one with {@code session/cancel}. {@link #cancelRunning} stops a
 * session's running turn and leaves its waiting turns queued. {@link #cancelAll} does both for
 * every turn of a session, and {@link #close()} for every session, refusing new turns from then
 * on. A running turn always ends with the agent's answer: the queue never abandons a prompt the
 * agent is still working on, because the agent would refuse the session's next prompt until it
 * has answered.
 *
 * <p><b>Limits.</b> The queue only knows the turns submitted to it: a prompt sent on the same
 * session directly through the client still collides with a queued one. A prompt that fails on the
 * client while the agent may still be working, as with the client's {@code promptTimeout}, ends
 * its turn, and the next turn may then be refused. The queue does not own the client: closing one
 * does not close the other.
 *
 * <p>This is an SDK feature above the protocol, not part of the ACP specification. It is safe to
 * use from several threads.
 *
 * @author Mark Pollack
 * @since 0.83.0
 * @see QueuedTurn
 * @see TurnListener
 */
public final class AcpTurnQueue implements AutoCloseable {

	/** The default of {@link Builder#maxWaitingTurns}: {@value}. */
	public static final int DEFAULT_MAX_WAITING_TURNS = 32;

	private static final Logger logger = LoggerFactory.getLogger(AcpTurnQueue.class);

	/**
	 * The turns the current thread is starting, when it is starting one: a turn that ends while
	 * its prompt is being sent (a call the client fails at once) starts the next turn from the
	 * outer loop instead of recursing, so a long queue of such turns cannot overflow the stack.
	 */
	private static final ThreadLocal<@Nullable ArrayDeque<QueuedTurn>> STARTING = new ThreadLocal<>();

	private final TurnSender sender;

	private final int maxWaitingTurns;

	private final TurnListener listener;

	private final Object lock = new Object();

	/** The sessions with a running turn; a lane leaves the map when its last turn ends. */
	private final Map<String, Lane> lanes = new HashMap<>();

	private boolean closed;

	AcpTurnQueue(TurnSender sender, int maxWaitingTurns, TurnListener listener) {
		this.sender = sender;
		this.maxWaitingTurns = maxWaitingTurns;
		this.listener = listener;
	}

	/**
	 * Creates a queue over an asynchronous client, with the defaults.
	 * @param client the client to send the prompts through
	 * @return the queue
	 */
	public static AcpTurnQueue create(AcpAsyncClient client) {
		return builder(client).build();
	}

	/**
	 * Creates a queue over a sync client, with the defaults. The queue sends through the client's
	 * {@link AcpSyncClient#async()} view, the same session and connection.
	 * @param client the client to send the prompts through
	 * @return the queue
	 */
	public static AcpTurnQueue create(AcpSyncClient client) {
		return builder(client).build();
	}

	/**
	 * Starts building a queue over an asynchronous client.
	 * @param client the client to send the prompts through
	 * @return a builder
	 */
	public static Builder builder(AcpAsyncClient client) {
		Assert.notNull(client, "The client must not be null");
		return new Builder(clientSender(client));
	}

	/**
	 * Starts building a queue over a sync client, through its {@link AcpSyncClient#async()} view.
	 * @param client the client to send the prompts through
	 * @return a builder
	 */
	public static Builder builder(AcpSyncClient client) {
		Assert.notNull(client, "The client must not be null");
		return builder(client.async());
	}

	private static TurnSender clientSender(AcpAsyncClient client) {
		return new TurnSender() {

			@Override
			public void send(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop,
					TurnCallback done) {
				// The client finds a prompt's sender when the prompt is subscribed, on the
				// subscribing thread: subscribed here as the submitter (or as no one), the prompt,
				// and a session/cancel its stop sends later, go as them and not as whoever this
				// thread's security context holds.
				AcpIdentityContext.runAs(identity, () -> client.prompt(request, stop)
					.switchIfEmpty(Mono.error(() -> new IllegalStateException("The prompt completed without an answer")))
					.subscribe(done::answered, done::failed));
			}

			@Override
			public @Nullable AcpIdentity currentIdentity() {
				return client.currentIdentity();
			}

		};
	}

	/**
	 * Submits a prompt turn. It starts at once if its session has no turn running, and otherwise
	 * waits for the session's earlier turns. The request is sent as it is, {@code _meta} included,
	 * and as the user who submits it, found on this thread now (see the class description).
	 * @param request the prompt, for any session the client knows
	 * @return the turn, to follow and to cancel
	 * @throws TurnQueueFullException if the session already has the most waiting turns allowed
	 * @throws IllegalStateException if the queue is closed
	 * @throws IllegalArgumentException if {@code request} is null or names no session
	 */
	public QueuedTurn submit(PromptRequest request) {
		Assert.notNull(request, "The prompt request must not be null");
		Assert.hasText(request.sessionId(), "The prompt request must name a session");
		AcpIdentity submitter = this.sender.currentIdentity();
		return enqueue(request.sessionId(), lane -> QueuedTurn.of(this, lane, request, submitter));
	}

	/**
	 * Submits a prompt turn whose request is built when the turn starts, with no caller known
	 * before then; see {@link #submit(String, AcpCaller, Supplier)}.
	 * @param sessionId the session
	 * @param requestAtStart builds the request when the turn starts
	 * @return the turn, to follow and to cancel
	 * @throws TurnQueueFullException if the session already has the most waiting turns allowed
	 * @throws IllegalStateException if the queue is closed
	 * @throws IllegalArgumentException if {@code sessionId} is blank or {@code requestAtStart} is
	 * null
	 */
	public QueuedTurn submit(String sessionId, Supplier<PromptRequest> requestAtStart) {
		return submit(sessionId, null, requestAtStart);
	}

	/**
	 * Submits a prompt turn whose request is built when the turn starts, for a prompt that should
	 * reflect what happened while it waited, such as what people said since the agent's last turn.
	 * The turn waits as {@link #submit(PromptRequest)} turns do; when it starts, the queue calls
	 * {@code requestAtStart} and sends what it returns, {@code _meta} included.
	 *
	 * <p>The supplier is called once, outside the queue's lock, on the thread that starts the turn:
	 * the submitting thread when the session is idle, otherwise the thread that delivered the
	 * previous turn's answer. It must be quick and must not block, and in particular must not wait
	 * for a turn of this queue. It is not called for a turn cancelled before it started. If it
	 * throws, returns null, or returns a request for another session, the turn fails
	 * ({@link QueuedTurn.State#FAILED}, its response completing with that exception or an
	 * {@link IllegalStateException}), nothing is sent, and the session's next turn starts.
	 *
	 * <p>The turn is sent as the user who submits it, found on this thread now, as
	 * {@link #submit(PromptRequest)} does; the supplier, which runs on another thread when the turn
	 * waited, need not find that user again. The supplier does not run as that user: code in it
	 * that reads a security context reads the starting thread's.
	 *
	 * <p>{@code caller} is for display only: it is {@link QueuedTurn#caller()} from submit on, so a
	 * UI can show whose turn waits. The caller the agent sees is the one the built request carries
	 * in its {@code _meta} (normally {@code caller.addToMeta(...)}); the queue never adds, changes
	 * or checks it.
	 * @param sessionId the session; the built request must name it
	 * @param caller who the turn is for, for display, or null for none
	 * @param requestAtStart builds the request when the turn starts
	 * @return the turn, to follow and to cancel
	 * @throws TurnQueueFullException if the session already has the most waiting turns allowed
	 * @throws IllegalStateException if the queue is closed
	 * @throws IllegalArgumentException if {@code sessionId} is blank or {@code requestAtStart} is
	 * null
	 */
	public QueuedTurn submit(String sessionId, @Nullable AcpCaller caller, Supplier<PromptRequest> requestAtStart) {
		Assert.hasText(sessionId, "The session id must not be blank");
		Assert.notNull(requestAtStart, "The request supplier must not be null");
		AcpIdentity submitter = this.sender.currentIdentity();
		return enqueue(sessionId, lane -> QueuedTurn.later(this, lane, sessionId, caller, requestAtStart, submitter));
	}

	private QueuedTurn enqueue(String sessionId, Function<Lane, QueuedTurn> newTurn) {
		QueuedTurn turn;
		synchronized (this.lock) {
			if (this.closed) {
				throw new IllegalStateException("The turn queue is closed");
			}
			Lane lane = this.lanes.get(sessionId);
			if (lane != null && lane.waiting.size() >= this.maxWaitingTurns) {
				throw new TurnQueueFullException(sessionId, this.maxWaitingTurns);
			}
			if (lane == null) {
				lane = new Lane(sessionId);
				this.lanes.put(sessionId, lane);
			}
			turn = newTurn.apply(lane);
			if (lane.running != null) {
				lane.waiting.add(turn);
				return turn;
			}
			lane.running = turn;
			turn.state(QueuedTurn.State.RUNNING);
		}
		start(turn);
		return turn;
	}

	/**
	 * How many turns of a session are waiting, the running one not counted.
	 * @param sessionId the session
	 * @return the number of waiting turns, 0 for a session the queue has no turn for
	 */
	public int waitingTurns(String sessionId) {
		synchronized (this.lock) {
			Lane lane = this.lanes.get(sessionId);
			return (lane != null) ? lane.waiting.size() : 0;
		}
	}

	/**
	 * The turns of a session the queue holds: the running one first, then the waiting ones in the
	 * order they will run. A chat UI can show each one's {@link QueuedTurn#caller()}. While a turn
	 * is ending (its response's callbacks and {@link TurnListener#turnFinished} running), it is
	 * still the first, in its end state, and the next turn has not started.
	 * @param sessionId the session
	 * @return a new, unmodifiable list, empty when the session has no turn running
	 */
	public List<QueuedTurn> turns(String sessionId) {
		synchronized (this.lock) {
			Lane lane = this.lanes.get(sessionId);
			if (lane == null) {
				return List.of();
			}
			List<QueuedTurn> turns = new ArrayList<>(lane.waiting.size() + 1);
			turns.add(lane.runningTurn());
			turns.addAll(lane.waiting);
			return List.copyOf(turns);
		}
	}

	/**
	 * Cancels every turn of a session, as {@link QueuedTurn#cancel()} cancels one: the waiting
	 * ones are removed, never sent, and their responses complete with a
	 * {@link CancellationException} before this method returns; the running one is stopped with
	 * {@code session/cancel} and ends with the agent's answer. The session takes new turns at once;
	 * they run after the stopped turn has ended.
	 * @param sessionId the session
	 * @return the number of waiting turns removed
	 */
	public int cancelAll(String sessionId) {
		List<QueuedTurn> removed = new ArrayList<>();
		List<QueuedTurn> stopped = new ArrayList<>();
		synchronized (this.lock) {
			Lane lane = this.lanes.get(sessionId);
			if (lane != null) {
				drainLane(lane, removed, stopped);
			}
		}
		finishCancelled(removed, "Cancelled with the other turns of session " + sessionId);
		stopped.forEach(turn -> turn.stop().cancel());
		return removed.size();
	}

	/**
	 * Stops the running turn of a session, if it has one, as {@link QueuedTurn#cancel()} stops a
	 * running turn: the client sends {@code session/cancel} for the session, and the turn ends with
	 * the agent's answer, normally stop reason {@code cancelled}. The waiting turns stay queued and
	 * run after it, in order. A turn already asked to stop is not asked again: nothing more is sent.
	 * A "Stop" button calls this; {@link #cancelAll} also removes the waiting turns.
	 * @param sessionId the session
	 * @return {@code true} if the session had a running turn, also one already asked to stop;
	 * {@code false} if it had none, or its turn is ending
	 */
	public boolean cancelRunning(String sessionId) {
		@Nullable QueuedTurn stopped = null;
		synchronized (this.lock) {
			Lane lane = this.lanes.get(sessionId);
			if (lane == null) {
				return false;
			}
			QueuedTurn running = lane.runningTurn();
			if (running.state() != QueuedTurn.State.RUNNING) {
				return false;
			}
			if (running.claimStop()) {
				stopped = running;
			}
		}
		if (stopped != null) {
			stopped.stop().cancel();
		}
		return true;
	}

	/**
	 * Closes the queue: it refuses new turns from now on, with {@link IllegalStateException}; every
	 * waiting turn is removed, never sent, and its response completes with a
	 * {@link CancellationException} before this method returns; every running turn is stopped
	 * with {@code session/cancel}, and its response still completes with the agent's answer. The
	 * client is not closed. Calling it again does nothing.
	 */
	@Override
	public void close() {
		List<QueuedTurn> removed = new ArrayList<>();
		List<QueuedTurn> stopped = new ArrayList<>();
		synchronized (this.lock) {
			if (this.closed) {
				return;
			}
			this.closed = true;
			this.lanes.values().forEach(lane -> drainLane(lane, removed, stopped));
		}
		finishCancelled(removed, "The turn queue closed before the turn started");
		stopped.forEach(turn -> turn.stop().cancel());
	}

	/**
	 * Whether {@link #close()} has been called.
	 * @return whether the queue is closed
	 */
	public boolean isClosed() {
		synchronized (this.lock) {
			return this.closed;
		}
	}

	/** Empties a lane's waiting turns into {@code removed} and claims its running turn's stop. */
	private void drainLane(Lane lane, List<QueuedTurn> removed, List<QueuedTurn> stopped) {
		for (QueuedTurn turn : lane.waiting) {
			turn.state(QueuedTurn.State.CANCELLED);
			removed.add(turn);
		}
		lane.waiting.clear();
		QueuedTurn running = lane.runningTurn();
		if (running.state() == QueuedTurn.State.RUNNING && running.claimStop()) {
			stopped.add(running);
		}
	}

	boolean cancel(QueuedTurn turn) {
		boolean removed;
		synchronized (this.lock) {
			removed = turn.state() == QueuedTurn.State.WAITING;
			if (removed) {
				turn.lane().waiting.remove(turn);
				turn.state(QueuedTurn.State.CANCELLED);
			}
			else if (turn.state() != QueuedTurn.State.RUNNING || !turn.claimStop()) {
				return false;
			}
		}
		if (removed) {
			finishCancelled(List.of(turn), "Cancelled before it started");
		}
		else {
			turn.stop().cancel();
		}
		return true;
	}

	private void finishCancelled(List<QueuedTurn> turns, String reason) {
		for (QueuedTurn turn : turns) {
			CancellationException cancelled = new CancellationException(reason);
			turn.future().completeExceptionally(cancelled);
			notifyFinished(turn, null, cancelled);
		}
	}

	/**
	 * Starts a turn the lock made running, and then any turn that the end of this one made running
	 * while its prompt was being sent on this thread.
	 */
	private void start(QueuedTurn first) {
		ArrayDeque<QueuedTurn> starting = STARTING.get();
		if (starting != null) {
			starting.add(first);
			return;
		}
		starting = new ArrayDeque<>();
		STARTING.set(starting);
		try {
			@Nullable QueuedTurn turn = first;
			while (turn != null) {
				send(turn);
				turn = starting.poll();
			}
		}
		finally {
			STARTING.remove();
		}
	}

	/**
	 * Builds the turn's request if it has none yet, tells the listener, and sends it; a request
	 * that cannot be built, or a send that throws, fails the turn.
	 */
	private void send(QueuedTurn turn) {
		PromptRequest request;
		try {
			request = turn.buildRequest();
		}
		catch (RuntimeException ex) {
			notify(this.listener::turnStarted, turn);
			finish(turn, null, ex);
			return;
		}
		notify(this.listener::turnStarted, turn);
		try {
			this.sender.send(request, turn.submitter(), turn.stop(), callback(turn));
		}
		catch (RuntimeException ex) {
			finish(turn, null, ex);
		}
	}

	private TurnCallback callback(QueuedTurn turn) {
		return new TurnCallback() {

			@Override
			public void answered(PromptResponse response) {
				finish(turn, response, null);
			}

			@Override
			public void failed(Throwable error) {
				finish(turn, null, error);
			}

		};
	}

	/**
	 * Ends a running turn with the agent's answer, or with {@code error}: completes its response,
	 * tells the listener, and only then starts the session's next turn. The turn stays its lane's
	 * running turn until then, so a turn submitted meanwhile, from a response callback or the
	 * listener, waits behind it instead of starting first.
	 */
	private void finish(QueuedTurn turn, @Nullable PromptResponse response, @Nullable Throwable error) {
		synchronized (this.lock) {
			if (turn.state() != QueuedTurn.State.RUNNING) {
				return;
			}
			turn.state((error == null) ? QueuedTurn.State.COMPLETED : QueuedTurn.State.FAILED);
		}
		if (error == null) {
			turn.future().complete(response);
		}
		else {
			turn.future().completeExceptionally(error);
		}
		notifyFinished(turn, response, error);
		QueuedTurn next;
		synchronized (this.lock) {
			Lane lane = turn.lane();
			next = lane.waiting.poll();
			lane.running = next;
			if (next != null) {
				next.state(QueuedTurn.State.RUNNING);
			}
			else {
				this.lanes.remove(lane.sessionId, lane);
			}
		}
		if (next != null) {
			start(next);
		}
	}

	private static void notify(Consumer<QueuedTurn> event, QueuedTurn turn) {
		try {
			event.accept(turn);
		}
		catch (RuntimeException ex) {
			logger.warn("Turn listener failed for {}: {}", turn, ex.toString(), ex);
		}
	}

	private void notifyFinished(QueuedTurn turn, @Nullable PromptResponse response, @Nullable Throwable error) {
		try {
			this.listener.turnFinished(turn, response, error);
		}
		catch (RuntimeException ex) {
			logger.warn("Turn listener failed for {}: {}", turn, ex.toString(), ex);
		}
	}

	/**
	 * One session's turns: the running one and those waiting behind it, guarded by the queue's
	 * lock. A lane exists exactly while its session has a running turn, or one that is ending.
	 */
	static final class Lane {

		private final String sessionId;

		private final ArrayDeque<QueuedTurn> waiting = new ArrayDeque<>();

		private @Nullable QueuedTurn running;

		Lane(String sessionId) {
			this.sessionId = sessionId;
		}

		QueuedTurn runningTurn() {
			QueuedTurn turn = this.running;
			if (turn == null) {
				throw new IllegalStateException("A lane without a running turn: " + this.sessionId);
			}
			return turn;
		}

	}

	/** Sends one prompt and reports its end exactly once; the queue's seam to the client. */
	@FunctionalInterface
	interface TurnSender {

		/** Sends {@code request} as {@code identity}, the turn's submitter, or as no one for null. */
		void send(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop, TurnCallback done);

		/** Who a turn submitted now on this thread is for; called by {@code submit}. */
		default @Nullable AcpIdentity currentIdentity() {
			return null;
		}

	}

	/** The end of a sent prompt: the answer, or the error. */
	interface TurnCallback {

		void answered(PromptResponse response);

		void failed(Throwable error);

	}

	/** Builds an {@link AcpTurnQueue}. */
	public static final class Builder {

		private final TurnSender sender;

		private int maxWaitingTurns = DEFAULT_MAX_WAITING_TURNS;

		private TurnListener listener = new TurnListener() {
		};

		private Builder(TurnSender sender) {
			this.sender = sender;
		}

		/**
		 * The most turns that may wait per session, besides the running one;
		 * {@value AcpTurnQueue#DEFAULT_MAX_WAITING_TURNS} by default. 0 lets no turn wait: a turn
		 * for a busy session is refused, as the agent would refuse it, but before it is sent.
		 * @param maxWaitingTurns the limit; not negative
		 * @return this builder
		 * @throws IllegalArgumentException if {@code maxWaitingTurns} is negative
		 */
		public Builder maxWaitingTurns(int maxWaitingTurns) {
			Assert.isTrue(maxWaitingTurns >= 0, "maxWaitingTurns must not be negative");
			this.maxWaitingTurns = maxWaitingTurns;
			return this;
		}

		/**
		 * The listener told when a turn starts and finishes; none by default.
		 * @param listener the listener
		 * @return this builder
		 * @throws IllegalArgumentException if {@code listener} is null
		 */
		public Builder listener(TurnListener listener) {
			Assert.notNull(listener, "The listener must not be null");
			this.listener = listener;
			return this;
		}

		/**
		 * Builds the queue.
		 * @return a new, open queue
		 */
		public AcpTurnQueue build() {
			return new AcpTurnQueue(this.sender, this.maxWaitingTurns, this.listener);
		}

	}

}
