/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.StopReason;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hammers one queue from many threads: submitters on a few shared sessions submit turns with
 * their request or with a supplier that builds it at start (a few of which fail), and cancel some
 * of their own turns, waiting or running, while a pool of "agent" threads answers each prompt a moment
 * after it was sent, some with a failure. Checked: a session never has two prompts out at once;
 * each submitter's turns on a session are sent in the order it submitted them; a turn cancelled
 * before it started is never sent, nor its supplier called; no supplier is called twice; the waiting bound holds; every turn ends; and the queue holds
 * nothing once all have.
 */
class AcpTurnQueueStressTest {

	private static final int SUBMITTERS = 8;

	private static final int TURNS_PER_SUBMITTER = 400;

	private static final int SESSIONS = 3;

	private static final int MAX_WAITING = 6;

	private final ExecutorService agentThreads = Executors.newFixedThreadPool(4);

	@AfterEach
	void stop() {
		agentThreads.shutdownNow();
	}

	/** Answers each prompt from an agent thread; counts prompts out per session. */
	private final class AsyncSender implements AcpTurnQueue.TurnSender {

		final Map<String, AtomicInteger> outstanding = new ConcurrentHashMap<>();

		final AtomicInteger overlaps = new AtomicInteger();

		final Map<String, List<String>> sentBySession = new ConcurrentHashMap<>();

		final Set<String> sent = ConcurrentHashMap.newKeySet();

		@Override
		public void send(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop,
				AcpTurnQueue.TurnCallback done) {
			String text = AcpTurnQueueTest.text(request);
			sent.add(text);
			sentBySession.computeIfAbsent(request.sessionId(), id -> new CopyOnWriteArrayList<>()).add(text);
			AtomicInteger out = outstanding.computeIfAbsent(request.sessionId(), id -> new AtomicInteger());
			if (out.incrementAndGet() > 1) {
				overlaps.incrementAndGet();
			}
			agentThreads.execute(() -> {
				spin();
				out.decrementAndGet();
				int roll = ThreadLocalRandom.current().nextInt(20);
				if (roll == 0) {
					done.failed(new IllegalStateException("agent failed"));
				}
				else {
					done.answered(stop.isCancelled() ? PromptResponse.cancelled() : PromptResponse.endTurn());
				}
			});
		}

	}

	private static void spin() {
		long until = System.nanoTime() + ThreadLocalRandom.current().nextLong(20_000);
		while (System.nanoTime() < until) {
			Thread.onSpinWait();
		}
	}

	@RepeatedTest(3)
	void manySubmittersAndCancellersKeepEverySessionsTurnsSerialAndOrdered() throws Exception {
		AsyncSender sender = new AsyncSender();
		AcpTurnQueue queue = new AcpTurnQueue(sender, MAX_WAITING, new TurnListener() {
		});
		List<QueuedTurn> accepted = new CopyOnWriteArrayList<>();
		AtomicInteger refused = new AtomicInteger();
		AtomicInteger boundBroken = new AtomicInteger();
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService submitters = Executors.newFixedThreadPool(SUBMITTERS);
		for (int s = 0; s < SUBMITTERS; s++) {
			int submitter = s;
			submitters.execute(() -> {
				awaitQuietly(go);
				List<QueuedTurn> mine = new ArrayList<>();
				ThreadLocalRandom random = ThreadLocalRandom.current();
				for (int i = 0; i < TURNS_PER_SUBMITTER; i++) {
					String session = "s" + random.nextInt(SESSIONS);
					try {
						QueuedTurn turn = submit(queue, session, submitter, i, random.nextInt(3));
						mine.add(turn);
						accepted.add(turn);
					}
					catch (TurnQueueFullException ex) {
						refused.incrementAndGet();
						spin();
					}
					if (queue.waitingTurns(session) > MAX_WAITING) {
						boundBroken.incrementAndGet();
					}
					if (!mine.isEmpty() && random.nextInt(4) == 0) {
						mine.get(random.nextInt(mine.size())).cancel();
					}
				}
			});
		}
		go.countDown();
		submitters.shutdown();
		assertThat(submitters.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

		int answered = 0;
		int cancelledBeforeStart = 0;
		int unbuilt = 0;
		for (QueuedTurn turn : accepted) {
			try {
				PromptResponse response = turn.response().get(30, TimeUnit.SECONDS);
				assertThat(response.stopReason()).isIn(StopReason.END_TURN, StopReason.CANCELLED);
				answered++;
			}
			catch (CancellationException ex) {
				assertThat(turn.state()).isEqualTo(QueuedTurn.State.CANCELLED);
				assertThat(sender.sent).doesNotContain(texts.get(turn));
				assertThat(builds).doesNotContainKey(texts.get(turn));
				cancelledBeforeStart++;
			}
			catch (java.util.concurrent.ExecutionException ex) {
				assertThat(turn.state()).isEqualTo(QueuedTurn.State.FAILED);
				if (turn.request().isEmpty()) {
					unbuilt++;
				}
			}
		}

		assertThat(sender.overlaps).hasValue(0);
		assertThat(boundBroken).hasValue(0);
		assertThat(answered).isPositive();
		assertThat(cancelledBeforeStart).isPositive();
		assertThat(accepted.size() + refused.get()).isEqualTo(SUBMITTERS * TURNS_PER_SUBMITTER);
		assertThat(sender.sent).hasSize(accepted.size() - cancelledBeforeStart - unbuilt);
		assertThat(builds.values()).allSatisfy(count -> assertThat(count).hasValue(1));
		assertThat(unbuilt).isPositive();
		for (int s = 0; s < SESSIONS; s++) {
			assertThat(queue.turns("s" + s)).isEmpty();
			assertSubmittersOrderKept(sender.sentBySession.getOrDefault("s" + s, List.of()));
		}
		queue.close();
	}

	/** Each accepted turn's text. */
	private final Map<QueuedTurn, String> texts = new ConcurrentHashMap<>();

	/** Supplied requests built, by text; each must be built at most once. */
	private final Map<String, AtomicInteger> builds = new ConcurrentHashMap<>();

	/**
	 * Submits a turn of one of three kinds: with its request, with a supplier that builds it when
	 * the turn starts, or (one supplier in thirty) with one that returns null.
	 */
	private QueuedTurn submit(AcpTurnQueue queue, String session, int submitter, int i, int kind) {
		String text = submitter + "-" + i;
		PromptRequest request = AcpTurnQueueTest.prompt(session, "p" + submitter, text);
		QueuedTurn turn;
		if (kind == 0) {
			turn = queue.submit(request);
		}
		else {
			boolean broken = ThreadLocalRandom.current().nextInt(30) == 0;
			turn = queue.submit(session, new AcpCaller("p" + submitter), () -> {
				builds.computeIfAbsent(text, t -> new AtomicInteger()).incrementAndGet();
				return broken ? null : request;
			});
		}
		texts.put(turn, text);
		return turn;
	}

	/** The prompts of each submitter appear in the order of their sequence numbers. */
	private static void assertSubmittersOrderKept(List<String> sent) {
		Map<String, Integer> last = new ConcurrentHashMap<>();
		for (String text : sent) {
			String[] parts = text.split("-");
			int sequence = Integer.parseInt(parts[1]);
			Integer previous = last.put(parts[0], sequence);
			assertThat(previous == null || previous < sequence).as("submitter %s order at %s", parts[0], text).isTrue();
		}
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new CompletionException(ex);
		}
	}

}
