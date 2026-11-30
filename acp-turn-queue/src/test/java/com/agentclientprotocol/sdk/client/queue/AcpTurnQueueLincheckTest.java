/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.jetbrains.lincheck.datastructures.IntGen;
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions;
import org.jetbrains.lincheck.datastructures.Operation;
import org.jetbrains.lincheck.datastructures.Param;
import org.jetbrains.lincheck.datastructures.Validate;
import org.junit.jupiter.api.Test;

/**
 * Model checks {@link AcpTurnQueue} with Lincheck: submitters, the agent answering a session's
 * running prompt, {@code cancelAll} and {@code close} race on two sessions with a bound of one
 * waiting turn. The sequential specification is the queue itself run one operation at a time.
 * Checked after every interleaving: a session never had two prompts out at once, and the queue's
 * view of each session is a running turn followed by waiting ones (none once closed).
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

		private volatile boolean overlapped;

		private final AcpTurnQueue queue = new AcpTurnQueue(this::send, 1, new TurnListener() {
		});

		private void send(PromptRequest request, CancellationSignal stop, AcpTurnQueue.TurnCallback done) {
			if (out.putIfAbsent(request.sessionId(), done) != null) {
				overlapped = true;
			}
		}

		@Operation
		public String submit(@Param(name = "session") int session) {
			try {
				queue.submit(new PromptRequest("s" + session, List.of(new TextContent("hi"))));
				return "OK";
			}
			catch (TurnQueueFullException ex) {
				return "FULL";
			}
			catch (IllegalStateException ex) {
				return "CLOSED";
			}
		}

		/** The agent answers the session's running prompt. */
		@Operation(nonParallelGroup = "agent")
		public boolean answer(@Param(name = "session") int session) {
			AcpTurnQueue.TurnCallback done = out.remove("s" + session);
			if (done == null) {
				return false;
			}
			done.answered(PromptResponse.endTurn());
			return true;
		}

		@Operation
		public int waiting(@Param(name = "session") int session) {
			return queue.waitingTurns("s" + session);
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

}
