/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.queue.QueuedTurn.State;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.StopReason;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The queue over a real client and a real agent in the same JVM ({@link InMemoryTransportPair}),
 * as an application runs its agent in process: the agent sees one prompt at a time per session,
 * in submission order and each with its own caller, never refuses one as concurrent, and sees
 * {@code session/cancel} only for a running turn.
 */
class TurnQueueEndToEndTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	private static final AcpCaller ALICE = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

	private final InMemoryTransportPair pair = InMemoryTransportPair.create();

	/** What the agent saw, per prompt: session, caller id and text. */
	private final List<String> seen = new CopyOnWriteArrayList<>();

	/** The session/cancel notifications the agent received, by session. */
	private final List<String> cancels = new CopyOnWriteArrayList<>();

	/** A prompt whose text names a gate waits for it (or for a cancel) before answering. */
	private final Map<String, CountDownLatch> gates = new ConcurrentHashMap<>();

	private final AtomicInteger active = new AtomicInteger();

	private final AtomicInteger overlaps = new AtomicInteger();

	private AcpSyncAgent agent;

	private AcpSyncClient client;

	@BeforeEach
	void start() {
		agent = AcpAgent.sync(pair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.cancelHandler(notification -> cancels.add(notification.sessionId()))
			.promptHandler((request, context) -> {
				if (active.incrementAndGet() > 1 && request.sessionId().equals("s1")) {
					overlaps.incrementAndGet();
				}
				try {
					String text = ((TextContent) request.prompt().get(0)).text();
					String caller = AcpCaller.fromMeta(request.meta()).map(AcpCaller::id).orElse("none");
					seen.add(request.sessionId() + ":" + caller + ":" + text);
					CountDownLatch gate = gates.get(text);
					if (gate != null) {
						context.onCancel(gate::countDown);
						awaitQuietly(gate);
					}
					return context.isCancelled() ? PromptResponse.cancelled() : PromptResponse.endTurn();
				}
				finally {
					active.decrementAndGet();
				}
			})
			.build();
		agent.start();
		client = AcpClient.sync(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		client.initialize();
	}

	@AfterEach
	void stop() {
		client.close();
		agent.close();
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			if (!latch.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
				throw new IllegalStateException("gate never opened");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private CountDownLatch gate(String text) {
		CountDownLatch gate = new CountDownLatch(1);
		gates.put(text, gate);
		return gate;
	}

	private static PromptRequest prompt(String session, AcpCaller caller, String text) {
		return new PromptRequest(session, List.of(new TextContent(text)), caller.addToMeta(null));
	}

	private static PromptResponse await(QueuedTurn turn) {
		return turn.response().orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).join();
	}

	/**
	 * Waits for the agent's cancel handler to have run {@code count} times. The SDK answers the
	 * cancelled prompt and runs the application's {@code session/cancel} handler independently, so
	 * the turn can end before the handler has recorded the cancel.
	 */
	private void awaitCancels(int count) throws InterruptedException {
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (cancels.size() < count && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
	}

	private void awaitSeen(int count) throws InterruptedException {
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (seen.size() < count && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
		assertThat(seen).hasSizeGreaterThanOrEqualTo(count);
	}

	@Test
	void bobAndAliceQueueOnOneSessionAndTheAgentSeesEachTurnsOwnCallerInOrder() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		CountDownLatch first = gate("bob 1");
		QueuedTurn bob1 = queue.submit(prompt("s1", BOB, "bob 1"));
		QueuedTurn alice1 = queue.submit(prompt("s1", ALICE, "alice 1"));
		QueuedTurn bob2 = queue.submit(prompt("s1", BOB, "bob 2"));
		QueuedTurn alice2 = queue.submit(prompt("s1", ALICE, "alice 2"));
		awaitSeen(1);
		assertThat(queue.waitingTurns("s1")).isEqualTo(3);
		assertThat(queue.turns("s1")).extracting(turn -> turn.caller().orElseThrow().id())
			.containsExactly("bob", "alice", "bob", "alice");

		first.countDown();

		assertThat(List.of(bob1, alice1, bob2, alice2)).allSatisfy(
				turn -> assertThat(await(turn).stopReason()).isEqualTo(StopReason.END_TURN));
		assertThat(seen).containsExactly("s1:bob:bob 1", "s1:alice:alice 1", "s1:bob:bob 2", "s1:alice:alice 2");
		assertThat(overlaps).hasValue(0);
		assertThat(cancels).isEmpty();
	}

	@Test
	void aRequestBuiltWhenItsTurnStartsCarriesWhatWasSaidWhileItWaited() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		List<String> saidToPeople = new CopyOnWriteArrayList<>();
		CountDownLatch blocked = gate("bob first");
		QueuedTurn bob = queue.submit(prompt("s1", BOB, "bob first"));
		QueuedTurn alice = queue.submit("s1", ALICE, () -> prompt("s1", ALICE,
				"since your last turn: [" + String.join("; ", saidToPeople) + "] alice asks"));
		awaitSeen(1);
		assertThat(alice.request()).isEmpty();
		assertThat(queue.turns("s1")).extracting(turn -> turn.caller().orElseThrow().id())
			.containsExactly("bob", "alice");

		saidToPeople.add("carol: the photos arrived");
		saidToPeople.add("dave: estimate attached");
		blocked.countDown();

		await(bob);
		assertThat(await(alice).stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(seen).containsExactly("s1:bob:bob first",
				"s1:alice:since your last turn: [carol: the photos arrived; dave: estimate attached] alice asks");
		assertThat(alice.request()).isPresent();
		assertThat(overlaps).hasValue(0);
	}

	@Test
	void sessionsRunIndependently() {
		AcpTurnQueue queue = AcpTurnQueue.create(client.async());
		CountDownLatch blocked = gate("slow");
		QueuedTurn slow = queue.submit(prompt("s1", BOB, "slow"));
		QueuedTurn behindSlow = queue.submit(prompt("s1", ALICE, "behind slow"));

		QueuedTurn elsewhere = queue.submit(prompt("s2", ALICE, "elsewhere"));

		assertThat(await(elsewhere).stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(slow.state()).isEqualTo(State.RUNNING);
		assertThat(behindSlow.state()).isEqualTo(State.WAITING);
		blocked.countDown();
		assertThat(await(behindSlow).stopReason()).isEqualTo(StopReason.END_TURN);
	}

	@Test
	void theBoundRefusesATurnBeforeItIsSent() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.builder(client).maxWaitingTurns(1).build();
		CountDownLatch blocked = gate("running");
		queue.submit(prompt("s1", BOB, "running"));
		QueuedTurn waiting = queue.submit(prompt("s1", ALICE, "waiting"));

		assertThatThrownBy(() -> queue.submit(prompt("s1", BOB, "refused")))
			.isInstanceOf(TurnQueueFullException.class);

		blocked.countDown();
		await(waiting);
		assertThat(seen).containsExactly("s1:bob:running", "s1:alice:waiting");
	}

	@Test
	void aCancelledWaitingTurnNeverReachesTheAgent() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		CountDownLatch blocked = gate("running");
		QueuedTurn running = queue.submit(prompt("s1", BOB, "running"));
		QueuedTurn cancelled = queue.submit(prompt("s1", ALICE, "cancelled"));
		QueuedTurn next = queue.submit(prompt("s1", BOB, "next"));
		awaitSeen(1);

		assertThat(cancelled.cancel()).isTrue();
		assertThatThrownBy(() -> cancelled.response().join()).isInstanceOf(CancellationException.class);
		blocked.countDown();

		assertThat(await(running).stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(await(next).stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(seen).containsExactly("s1:bob:running", "s1:bob:next");
		assertThat(cancels).isEmpty();
	}

	@Test
	void aCancelledRunningTurnSendsSessionCancelAndEndsWithTheAgentsAnswer() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		gate("running");
		QueuedTurn running = queue.submit(prompt("s1", BOB, "running"));
		QueuedTurn next = queue.submit(prompt("s1", ALICE, "next"));
		awaitSeen(1);

		assertThat(running.cancel()).isTrue();

		assertThat(await(running).stopReason()).isEqualTo(StopReason.CANCELLED);
		assertThat(await(next).stopReason()).isEqualTo(StopReason.END_TURN);
		awaitCancels(1);
		assertThat(cancels).containsExactly("s1");
		assertThat(seen).containsExactly("s1:bob:running", "s1:alice:next");
		assertThat(overlaps).hasValue(0);
	}

	@Test
	void closeCancelsTheWaitingTurnsAndStopsTheRunningOne() throws Exception {
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		gate("running");
		QueuedTurn running = queue.submit(prompt("s1", BOB, "running"));
		QueuedTurn waiting = queue.submit(prompt("s1", ALICE, "waiting"));
		awaitSeen(1);

		queue.close();

		assertThat(waiting.response()).isCancelled();
		assertThat(await(running).stopReason()).isEqualTo(StopReason.CANCELLED);
		assertThat(seen).containsExactly("s1:bob:running");
		awaitCancels(1);
		assertThat(cancels).containsExactly("s1");
		// the client is the application's, still open
		assertThat(client.prompt(prompt("s1", ALICE, "direct")).stopReason()).isEqualTo(StopReason.END_TURN);
	}

	@Test
	void theBuilderChecksItsArguments() {
		assertThatThrownBy(() -> AcpTurnQueue.builder(client).maxWaitingTurns(-1))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpTurnQueue.builder(client).listener(null))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
