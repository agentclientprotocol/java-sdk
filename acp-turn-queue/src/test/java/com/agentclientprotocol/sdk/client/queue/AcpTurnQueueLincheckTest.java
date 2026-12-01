/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.jetbrains.lincheck.datastructures.IntGen;
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions;
import org.jetbrains.lincheck.datastructures.Operation;
import org.jetbrains.lincheck.datastructures.Param;
import org.jetbrains.lincheck.datastructures.Validate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Model checks {@link AcpTurnQueue} with Lincheck: submitters (with a request, and with a
 * supplier that builds it when the turn starts), the agent answering a session's
 * running turn, {@code cancelRunning}, {@code cancelAll} and {@code close} race on two sessions with a bound of one
 * waiting turn. The sequential specification is the queue itself run one operation at a time.
 * Checked after every interleaving: a session never had two prompts out at once, and the queue's
 * view of each session is a running turn followed by waiting ones (none once closed).
 *
 * <p>A supplier that fails is left to the stress and unit tests: its turn is running while the
 * supplier runs, outside the queue's lock, and then ends by itself, a moment a sequential
 * specification, where the failure is part of {@code submit}, cannot show.
 */
class AcpTurnQueueLincheckTest {

	/** Multiplies the scenarios explored; CI's lincheck job raises it with -Dlincheck.scale. */
	private static final int SCALE = Integer.getInteger("lincheck.scale", 1);

	@Test
	void turnQueueIsLinearizable() {
		new ModelCheckingOptions().iterations(30 * SCALE)
			.invocationsPerIteration(100)
			.threads(2)
			.actorsPerThread(3)
			.actorsBefore(1)
			.actorsAfter(1)
			.check(Queue.class);
	}

	@Param(name = "session", gen = IntGen.class, conf = "0:1")
	public static class Queue {

		/** The prompt each session has out, answered by {@link #answer}. */
		private final Map<String, AcpTurnQueue.TurnCallback> out = new ConcurrentHashMap<>();

		/** The same prompts by request, so the agent can answer the one the queue says is running. */
		private final Map<PromptRequest, AcpTurnQueue.TurnCallback> byRequest = new ConcurrentHashMap<>();

		private volatile boolean overlapped;

		private final AtomicInteger submitted = new AtomicInteger();

		private final AcpTurnQueue queue = new AcpTurnQueue(this::send, 1, new TurnListener() {
		});

		private void send(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop,
				AcpTurnQueue.TurnCallback done) {
			if (out.putIfAbsent(request.sessionId(), done) != null) {
				overlapped = true;
			}
			byRequest.put(request, done);
		}

		@Operation
		public String submit(@Param(name = "session") int session) {
			// a distinct prompt per submit: requests are records, compared by value
			PromptRequest request = new PromptRequest("s" + session,
					List.of(new TextContent("turn " + submitted.incrementAndGet())));
			try {
				queue.submit(request);
				return "OK";
			}
			catch (TurnQueueFullException ex) {
				return "FULL";
			}
			catch (IllegalStateException ex) {
				return "CLOSED";
			}
		}

		/** A turn whose request is built when it starts. */
		@Operation
		public String submitLater(@Param(name = "session") int session) {
			RequestAtStart requestAtStart = new RequestAtStart("s" + session, "turn " + submitted.incrementAndGet());
			try {
				queue.submit(requestAtStart.sessionId, null, requestAtStart);
				return "OK";
			}
			catch (TurnQueueFullException ex) {
				return "FULL";
			}
			catch (IllegalStateException ex) {
				return "CLOSED";
			}
		}

		/**
		 * The agent answers the session's running turn. A turn becomes running under the queue's
		 * lock, and its request is built and sent just after the lock is released, so the agent
		 * waits for the prompt to arrive, as a real agent answers only what it has received. Only
		 * this answer ends a running turn here, so the turn read is still running when answered.
		 */
		@Operation(nonParallelGroup = "agent")
		public boolean answer(@Param(name = "session") int session) {
			while (true) {
				List<QueuedTurn> turns = queue.turns("s" + session);
				if (turns.isEmpty()) {
					return false;
				}
				QueuedTurn running = turns.get(0);
				while (running.state() == QueuedTurn.State.RUNNING) {
					PromptRequest sent = running.request().orElse(null);
					AcpTurnQueue.TurnCallback done = (sent != null) ? byRequest.remove(sent) : null;
					if (done != null) {
						out.remove("s" + session, done);
						done.answered(PromptResponse.endTurn());
						return true;
					}
					Thread.onSpinWait();
				}
			}
		}

		@Operation
		public int waiting(@Param(name = "session") int session) {
			return queue.waitingTurns("s" + session);
		}

		/** Stops the running turn; it still ends only when the agent answers it. */
		@Operation
		public boolean cancelRunning(@Param(name = "session") int session) {
			return queue.cancelRunning("s" + session);
		}

		@Operation
		public int cancelAll(@Param(name = "session") int session) {
			return queue.cancelAll("s" + session);
		}

		@Operation
		public void close() {
			queue.close();
		}

		@Validate
		public void oneTurnPerSessionAndAConsistentView() {
			if (overlapped) {
				throw new IllegalStateException("a session had two prompts out at once");
			}
			for (int session = 0; session <= 1; session++) {
				List<QueuedTurn> turns = queue.turns("s" + session);
				for (int i = 0; i < turns.size(); i++) {
					QueuedTurn.State expected = (i == 0) ? QueuedTurn.State.RUNNING : QueuedTurn.State.WAITING;
					if (turns.get(i).state() != expected) {
						throw new IllegalStateException("turn " + i + " of s" + session + " is " + turns.get(i).state());
					}
				}
				if (queue.isClosed() && turns.size() > 1) {
					throw new IllegalStateException("a closed queue still holds waiting turns");
				}
				if (turns.isEmpty() == out.containsKey("s" + session)) {
					throw new IllegalStateException("the queue and the agent disagree about s" + session);
				}
			}
		}

	}

	/**
	 * Builds a turn's request when it starts. A class rather than a lambda: the operations create
	 * no lambda, because linking a lambda's call site the first time runs inside the model-checked
	 * operation, and how much of that JDK code runs depends on what the JVM linked earlier, which
	 * Lincheck reports as a hang in one execution and non-determinism in its replay.
	 */
	static final class RequestAtStart implements Supplier<PromptRequest> {

		final String sessionId;

		private final String text;

		RequestAtStart(String sessionId, String text) {
			this.sessionId = sessionId;
			this.text = text;
		}

		@Override
		public PromptRequest get() {
			return new PromptRequest(this.sessionId, List.of(new TextContent(this.text)));
		}

	}

}
