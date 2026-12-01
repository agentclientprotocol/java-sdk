/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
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
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.StopReason;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who a queued turn reaches the agent as, over a real client and agent in the same JVM
 * ({@link InMemoryTransportPair}). The client's {@link AcpIdentityCapture} reads a thread-local
 * that stands in for a framework's security context (Spring's {@code SecurityContextHolder}). A
 * turn that waits is sent later, from the thread that delivered the previous turn's answer, where
 * that context is someone else's or no one's; the turn must still reach the agent as the user who
 * submitted it, and never as anyone else.
 */
class TurnQueueIdentityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpIdentity BOB = AcpIdentity.of("bob");

	private static final AcpIdentity ALICE = AcpIdentity.of("alice");

	private static final AcpIdentity CAROL = AcpIdentity.of("carol");

	private static final AcpIdentity MALLORY = AcpIdentity.of("mallory");

	/**
	 * The client application's security context. Set on a thread, it says who that thread's
	 * request is for, or (empty) that it is for no one; unset, the thread is one the application
	 * did not prepare, such as the one delivering an agent's answer.
	 */
	private static final ThreadLocal<Optional<AcpIdentity>> SECURITY = new ThreadLocal<>();

	/** What a thread the application did not prepare holds: no one, or a context left behind. */
	private volatile @Nullable AcpIdentity leftBehind;

	private final AcpIdentityCapture capture = () -> {
		Optional<AcpIdentity> set = SECURITY.get();
		return (set != null) ? set.orElse(null) : this.leftBehind;
	};

	private final InMemoryTransportPair pair = InMemoryTransportPair.create();

	/** What the agent saw, per prompt: its text and who it came from. */
	private final List<String> seen = new CopyOnWriteArrayList<>();

	/** A prompt whose text names a gate waits for it before answering. */
	private final Map<String, CountDownLatch> gates = new ConcurrentHashMap<>();

	private final AtomicInteger sessions = new AtomicInteger();

	private AcpSyncAgent agent;

	private AcpSyncClient client;

	@AfterEach
	void stop() {
		if (client != null) {
			client.close();
		}
		if (agent != null) {
			agent.close();
		}
	}

	private void start(AcpSessionAccess access) {
		agent = AcpAgent.sync(pair.agentTransport())
			.requestTimeout(TIMEOUT)
			.sessionAccess(access)
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.newSessionHandler(
					request -> new AcpSchema.NewSessionResponse("s" + sessions.incrementAndGet(), null, null))
			.promptHandler((request, context) -> {
				String text = ((TextContent) request.prompt().get(0)).text();
				AcpIdentity identity = context.getIdentity();
				seen.add(text + " as " + ((identity != null) ? identity.subject() : "no one"));
				CountDownLatch gate = gates.get(text);
				if (gate != null) {
					awaitQuietly(gate);
				}
				return PromptResponse.endTurn();
			})
			.build();
		agent.start();
		client = AcpClient.sync(pair.clientTransport()).requestTimeout(TIMEOUT).identityCapture(capture).build();
		as(null, () -> client.initialize());
	}

	private static <T> T as(@Nullable AcpIdentity identity, Callable<T> call) {
		SECURITY.set(Optional.ofNullable(identity));
		try {
			return call.call();
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
		finally {
			SECURITY.remove();
		}
	}

	private String newSession(AcpIdentity owner) {
		return as(owner, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId());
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

	private void awaitSeen(int count) throws InterruptedException {
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (seen.size() < count && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
		assertThat(seen).hasSizeGreaterThanOrEqualTo(count);
	}

	private static PromptRequest prompt(String session, String text) {
		return new PromptRequest(session, List.of(new TextContent(text)));
	}

	/** Waits for the turn's end: its answer, or the error it failed with. */
	private static Object outcome(QueuedTurn turn) {
		return turn.response()
			.orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
			.handle((response, error) -> (error instanceof CompletionException wrapped && wrapped.getCause() != null)
					? wrapped.getCause() : (error != null) ? error : response)
			.join();
	}

	@Test
	void aTurnThatWaitedReachesTheAgentAsTheUserWhoSubmittedIt() throws Exception {
		start(AcpSessionAccess.anyone());
		String session = newSession(BOB);
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		CountDownLatch first = gate("bob 1");
		QueuedTurn bob = as(BOB, () -> queue.submit(prompt(session, "bob 1")));
		QueuedTurn alice = as(ALICE, () -> queue.submit(prompt(session, "alice 1")));
		awaitSeen(1);
		assertThat(alice.state()).isEqualTo(State.WAITING);

		first.countDown();

		assertThat(outcome(bob)).isEqualTo(PromptResponse.endTurn());
		assertThat(outcome(alice)).isEqualTo(PromptResponse.endTurn());
		assertThat(seen).containsExactly("bob 1 as bob", "alice 1 as alice");
	}

	@Test
	void aTurnNeverReachesTheAgentAsAnotherUserThoughTheSendingThreadHoldsOne() throws Exception {
		start(AcpSessionAccess.anyone());
		leftBehind = MALLORY;
		String session = newSession(BOB);
		AcpTurnQueue queue = AcpTurnQueue.create(client.async());
		CountDownLatch first = gate("bob 1");
		QueuedTurn bob = as(BOB, () -> queue.submit(prompt(session, "bob 1")));
		QueuedTurn alice = as(ALICE, () -> queue.submit(prompt(session, "alice 1")));
		QueuedTurn anonymous = as(null, () -> queue.submit(prompt(session, "anonymous")));
		QueuedTurn carol = as(CAROL, () -> queue.submit(session, null, () -> prompt(session, "carol built")));
		awaitSeen(1);

		first.countDown();

		for (QueuedTurn turn : List.of(bob, alice, anonymous, carol)) {
			assertThat(outcome(turn)).isEqualTo(PromptResponse.endTurn());
		}
		assertThat(seen).containsExactly("bob 1 as bob", "alice 1 as alice", "anonymous as no one",
				"carol built as carol");
	}

	@Test
	void underOwnerOnlyTheOwnersQueuedTurnIsAcceptedAndNoOneElsesTurnPassesAsTheOwner() throws Exception {
		start(AcpSessionAccess.ownerOnly());
		// the thread that delivers the owner's answer still holds the owner's context
		leftBehind = BOB;
		String session = newSession(BOB);
		AcpTurnQueue queue = AcpTurnQueue.create(client);
		CountDownLatch first = gate("bob 1");
		QueuedTurn bob1 = as(BOB, () -> queue.submit(prompt(session, "bob 1")));
		QueuedTurn bob2 = as(BOB, () -> queue.submit(prompt(session, "bob 2")));
		QueuedTurn alice = as(ALICE, () -> queue.submit(prompt(session, "alice 1")));
		awaitSeen(1);

		first.countDown();

		assertThat(outcome(bob1)).isEqualTo(PromptResponse.endTurn());
		assertThat(outcome(bob2)).isEqualTo(PromptResponse.endTurn());
		assertThat(outcome(alice)).isInstanceOfSatisfying(AcpError.class,
				error -> assertThat(error.getCode()).isEqualTo(AcpErrorCodes.RESOURCE_NOT_FOUND));
		assertThat(seen).containsExactly("bob 1 as bob", "bob 2 as bob");
	}

	@Test
	void aTurnForAnIdleSessionIsSentAsItsSubmitterAtOnce() {
		start(AcpSessionAccess.anyone());
		String session = newSession(BOB);
		AcpTurnQueue queue = AcpTurnQueue.create(client);

		QueuedTurn alice = as(ALICE, () -> queue.submit(prompt(session, "alice now")));

		assertThat(outcome(alice)).isEqualTo(PromptResponse.endTurn());
		assertThat(alice.response().join().stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(seen).containsExactly("alice now as alice");
	}

}
