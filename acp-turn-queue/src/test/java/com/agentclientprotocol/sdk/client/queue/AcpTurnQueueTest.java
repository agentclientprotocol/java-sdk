/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.queue.QueuedTurn.State;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The queue's rules against a client stand-in that only records what would be sent: one turn per
 * session at a time, in submission order; sessions independent; the bound; cancelling a waiting
 * turn (nothing sent) and a running one (the stop signal); close; and the listener.
 */
class AcpTurnQueueTest {

	private final FakeSender sender = new FakeSender();

	private final List<String> events = new CopyOnWriteArrayList<>();

	private final TurnListener recorder = new TurnListener() {

		@Override
		public void turnStarted(QueuedTurn turn) {
			events.add("started " + text(turn));
		}

		@Override
		public void turnFinished(QueuedTurn turn, @Nullable PromptResponse response, @Nullable Throwable error) {
			events.add("finished " + text(turn) + " " + turn.state());
		}

	};

	private AcpTurnQueue queue(int maxWaitingTurns) {
		return new AcpTurnQueue(sender, maxWaitingTurns, recorder);
	}

	static PromptRequest prompt(String session, String caller, String text) {
		Map<String, Object> meta = new AcpCaller(caller).addToMeta(Map.of("traceparent", "00-" + text));
		return new PromptRequest(session, List.of(new TextContent(text)), meta);
	}

	/** The turn's text, or what it was submitted as when its request was never built. */
	static String text(QueuedTurn turn) {
		return turn.request().map(AcpTurnQueueTest::text).orElse("unbuilt " + turn.caller().map(AcpCaller::id).orElse("?"));
	}

	static String text(PromptRequest request) {
		return ((TextContent) request.prompt().get(0)).text();
	}

	@Test
	void aTurnForAnIdleSessionStartsAtOnce() {
		AcpTurnQueue queue = queue(4);
		PromptRequest request = prompt("s1", "bob", "one");

		QueuedTurn turn = queue.submit(request);

		assertThat(turn.state()).isEqualTo(State.RUNNING);
		assertThat(sender.sent).singleElement().satisfies(sent -> assertThat(sent.request()).isSameAs(request));
		assertThat(queue.waitingTurns("s1")).isZero();
		assertThat(queue.turns("s1")).containsExactly(turn);
		assertThat(events).containsExactly("started one");
	}

	@Test
	void turnsOfOneSessionRunOneAtATimeInSubmissionOrder() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn three = queue.submit(prompt("s1", "bob", "three"));

		assertThat(sender.sent).hasSize(1);
		assertThat(queue.turns("s1")).containsExactly(one, two, three);
		assertThat(queue.waitingTurns("s1")).isEqualTo(2);
		assertThat(two.state()).isEqualTo(State.WAITING);

		sender.get(0).answer(PromptResponse.endTurn());
		assertThat(one.response()).isCompletedWithValue(PromptResponse.endTurn());
		assertThat(one.state()).isEqualTo(State.COMPLETED);
		assertThat(sender.requests()).containsExactly(one.request().orElseThrow(), two.request().orElseThrow());
		assertThat(two.state()).isEqualTo(State.RUNNING);

		sender.get(1).answer(PromptResponse.refusal());
		sender.get(2).answer(PromptResponse.endTurn());

		assertThat(sender.requests()).containsExactly(one.request().orElseThrow(), two.request().orElseThrow(), three.request().orElseThrow());
		assertThat(two.response()).isCompletedWithValue(PromptResponse.refusal());
		assertThat(three.response()).isCompletedWithValue(PromptResponse.endTurn());
		assertThat(queue.turns("s1")).isEmpty();
		assertThat(events).containsExactly("started one", "finished one COMPLETED", "started two",
				"finished two COMPLETED", "started three", "finished three COMPLETED");
	}

	/** Records each turn's response as it completes, beside the listener's events. */
	private QueuedTurn recorded(QueuedTurn turn) {
		turn.response().whenComplete((response, error) -> events.add("response " + text(turn)));
		return turn;
	}

	@Test
	void aTurnsResponseCompletesBeforeTurnFinishedAndTheNextTurnStartsAfterBoth() {
		AcpTurnQueue queue = queue(4);
		recorded(queue.submit(prompt("s1", "bob", "one")));
		recorded(queue.submit(prompt("s1", "alice", "two")));
		recorded(queue.submit(prompt("s1", "bob", "three")));

		sender.get(0).answer(PromptResponse.endTurn());
		sender.get(1).fail(new IllegalStateException("connection closed"));

		assertThat(events).containsExactly("started one", "response one", "finished one COMPLETED", "started two",
				"response two", "finished two FAILED", "started three");
	}

	@Test
	void aTurnSubmittedWhenTheLastTurnsResponseCompletesStartsAfterThatTurnFinished() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = recorded(queue.submit(prompt("s1", "bob", "one")));
		one.response().whenComplete((response, error) -> recorded(queue.submit(prompt("s1", "alice", "two"))));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(events).containsExactly("started one", "response one", "finished one COMPLETED", "started two");
		assertThat(queue.turns("s1")).singleElement().satisfies(turn -> assertThat(text(turn)).isEqualTo("two"));
	}

	@Test
	void aCancelledWaitingTurnsResponseCompletesBeforeTurnFinished() {
		AcpTurnQueue queue = queue(4);
		recorded(queue.submit(prompt("s1", "bob", "one")));
		QueuedTurn two = recorded(queue.submit(prompt("s1", "alice", "two")));

		two.cancel();

		assertThat(events).containsExactly("started one", "response two", "finished two CANCELLED");
	}

	@Test
	void turnFinishedIsGivenTheResponseOrTheError() {
		List<String> outcomes = new CopyOnWriteArrayList<>();
		AcpTurnQueue queue = new AcpTurnQueue(sender, 4, new TurnListener() {

			@Override
			public void turnFinished(QueuedTurn turn, @Nullable PromptResponse response, @Nullable Throwable error) {
				assertThat(turn.response()).isDone();
				outcomes.add(text(turn) + " " + ((response != null) ? response.stopReason().value()
						: error.getClass().getSimpleName() + ": " + error.getMessage()));
			}

		});
		queue.submit(prompt("s1", "bob", "one"));
		queue.submit(prompt("s1", "alice", "two"));
		queue.submit(prompt("s1", "carol", "three")).cancel();
		queue.submit("s1", new AcpCaller("dave"), () -> {
			throw new IllegalStateException("conversation gone");
		});

		sender.get(0).answer(PromptResponse.endTurn());
		sender.get(1).fail(new IllegalStateException("connection closed"));

		assertThat(outcomes).containsExactly("three CancellationException: Cancelled before it started",
				"one end_turn", "two IllegalStateException: connection closed",
				"unbuilt dave IllegalStateException: conversation gone");
	}

	@Test
	void eachTurnIsSentAsTheUserWhoSubmittedItNotTheOneOnTheSendingThread() {
		AcpTurnQueue queue = queue(4);
		AcpIdentity bob = AcpIdentity.of("bob");
		AcpIdentity alice = AcpIdentity.of("alice");
		AcpIdentity carol = AcpIdentity.of("carol");
		sender.signedIn.set(bob);
		queue.submit(prompt("s1", "bob", "one"));
		sender.signedIn.set(alice);
		queue.submit(prompt("s1", "alice", "two"));
		sender.signedIn.set(carol);
		queue.submit("s1", new AcpCaller("carol"), () -> prompt("s1", "carol", "three"));
		sender.signedIn.remove();
		queue.submit(prompt("s1", "nobody", "four"));

		// the answers are delivered on a thread signed in as someone else
		sender.signedIn.set(AcpIdentity.of("mallory"));
		for (int i = 0; i < 4; i++) {
			sender.get(i).answer(PromptResponse.endTurn());
		}
		sender.signedIn.remove();

		assertThat(sender.sent).extracting(sent -> (sent.identity() != null) ? sent.identity().subject() : "no one")
			.containsExactly("bob", "alice", "carol", "no one");
	}

	@Test
	void cancelAllWhileATurnIsEndingRemovesTheWaitingTurnsAndStopsNothing() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		List<Integer> removed = new CopyOnWriteArrayList<>();
		one.response().whenComplete((response, error) -> removed.add(queue.cancelAll("s1")));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(removed).containsExactly(1);
		assertThat(two.state()).isEqualTo(State.CANCELLED);
		assertThat(sender.get(0).stop().isCancelled()).isFalse();
		assertThat(sender.sent).hasSize(1);
		assertThat(queue.turns("s1")).isEmpty();
	}

	@Test
	void eachTurnIsSentAsTheRequestThatWasSubmittedMetaAndCallerIncluded() {
		AcpTurnQueue queue = queue(4);
		PromptRequest bobs = prompt("s1", "bob", "one");
		PromptRequest alices = prompt("s1", "alice", "two");
		QueuedTurn bob = queue.submit(bobs);
		QueuedTurn alice = queue.submit(alices);

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(sender.get(0).request()).isSameAs(bobs);
		assertThat(sender.get(1).request()).isSameAs(alices);
		assertThat(sender.get(1).request().meta()).isEqualTo(new AcpCaller("alice").addToMeta(Map.of("traceparent", "00-two")));
		assertThat(bob.caller()).contains(new AcpCaller("bob"));
		assertThat(alice.caller()).contains(new AcpCaller("alice"));
		assertThat(alice.sessionId()).isEqualTo("s1");
		assertThat(alice).hasToString("QueuedTurn[session=s1, caller=alice, state=RUNNING]");
		QueuedTurn anonymous = queue.submit(new PromptRequest("s2", List.of(new TextContent("x"))));
		assertThat(anonymous.caller()).isEmpty();
		assertThat(anonymous).hasToString("QueuedTurn[session=s2, caller=none, state=RUNNING]");
	}

	@Test
	void sessionsDoNotWaitForEachOther() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn first = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn second = queue.submit(prompt("s2", "alice", "two"));

		assertThat(first.state()).isEqualTo(State.RUNNING);
		assertThat(second.state()).isEqualTo(State.RUNNING);
		sender.get(1).answer(PromptResponse.endTurn());
		assertThat(second.response()).isCompleted();
		assertThat(first.response()).isNotDone();
	}

	@Test
	void aSessionHoldsAtMostTheLimitOfWaitingTurns() {
		AcpTurnQueue queue = queue(2);
		queue.submit(prompt("s1", "bob", "running"));
		queue.submit(prompt("s1", "bob", "waiting 1"));
		queue.submit(prompt("s1", "bob", "waiting 2"));

		assertThatThrownBy(() -> queue.submit(prompt("s1", "alice", "too many")))
			.isInstanceOfSatisfying(TurnQueueFullException.class, ex -> {
				assertThat(ex.getSessionId()).isEqualTo("s1");
				assertThat(ex.getMaxWaitingTurns()).isEqualTo(2);
				assertThat(ex).hasMessageContaining("s1").hasMessageContaining("2");
			});
		assertThat(sender.sent).hasSize(1);
		assertThat(queue.waitingTurns("s1")).isEqualTo(2);
		// another session has its own bound
		queue.submit(prompt("s2", "alice", "elsewhere"));
		// once a turn has ended there is room again
		sender.get(0).answer(PromptResponse.endTurn());
		assertThat(queue.submit(prompt("s1", "alice", "now")).state()).isEqualTo(State.WAITING);
	}

	@Test
	void aLimitOfZeroRefusesATurnForABusySessionBeforeItIsSent() {
		AcpTurnQueue queue = queue(0);
		queue.submit(prompt("s1", "bob", "running"));

		assertThatThrownBy(() -> queue.submit(prompt("s1", "alice", "refused")))
			.isInstanceOf(TurnQueueFullException.class);
		sender.get(0).answer(PromptResponse.endTurn());
		assertThat(queue.submit(prompt("s1", "alice", "accepted")).state()).isEqualTo(State.RUNNING);
		assertThat(sender.sent).hasSize(2);
	}

	@Test
	void cancellingAWaitingTurnRemovesItWithoutSendingAnything() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn three = queue.submit(prompt("s1", "bob", "three"));

		assertThat(two.cancel()).isTrue();

		assertThat(two.state()).isEqualTo(State.CANCELLED);
		assertThat(two.response()).isCancelled();
		assertThatThrownBy(() -> two.response().join()).isInstanceOf(CancellationException.class)
			.hasMessage("Cancelled before it started");
		assertThat(two.cancel()).isFalse();
		assertThat(queue.turns("s1")).containsExactly(one, three);
		assertThat(sender.get(0).stop().isCancelled()).isFalse();
		sender.get(0).answer(PromptResponse.endTurn());
		assertThat(sender.requests()).containsExactly(one.request().orElseThrow(), three.request().orElseThrow());
		assertThat(events).contains("finished two CANCELLED");
	}

	@Test
	void cancellingTheRunningTurnStopsItAndTheNextWaitsForTheAnswer() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));

		assertThat(one.cancel()).isTrue();

		assertThat(sender.get(0).stop().isCancelled()).isTrue();
		assertThat(one.cancel()).isFalse();
		assertThat(one.state()).isEqualTo(State.RUNNING);
		assertThat(one.response()).isNotDone();
		assertThat(sender.sent).hasSize(1);

		sender.get(0).answer(PromptResponse.cancelled());

		assertThat(one.response()).isCompletedWithValue(PromptResponse.cancelled());
		assertThat(two.state()).isEqualTo(State.RUNNING);
		assertThat(sender.get(1).stop().isCancelled()).isFalse();
		assertThat(one.cancel()).isFalse();
	}

	@Test
	void cancellingTheResponseFutureCancelsTheTurn() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn three = queue.submit(prompt("s1", "bob", "three"));

		assertThat(two.response().cancel(true)).isTrue();
		assertThat(two.state()).isEqualTo(State.CANCELLED);

		assertThat(one.response().cancel(false)).isTrue();
		assertThat(sender.get(0).stop().isCancelled()).isTrue();
		assertThat(one.state()).isEqualTo(State.RUNNING);
		assertThat(three.state()).isEqualTo(State.WAITING);
		assertThat(one.cancel()).isFalse();

		// the lane still waits for the agent's answer, which the cancelled future does not keep
		sender.get(0).answer(PromptResponse.cancelled());
		assertThat(one.state()).isEqualTo(State.COMPLETED);
		assertThat(one.response()).isCancelled();
		assertThat(sender.requests()).containsExactly(one.request().orElseThrow(), three.request().orElseThrow());
	}

	@Test
	void aFailedPromptFailsItsTurnAndTheNextStarts() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		IllegalStateException failure = new IllegalStateException("connection closed");

		sender.get(0).fail(failure);

		assertThat(one.state()).isEqualTo(State.FAILED);
		assertThatThrownBy(() -> one.response().join()).isInstanceOf(CompletionException.class).hasCause(failure);
		assertThat(two.state()).isEqualTo(State.RUNNING);
		// a second end of the same prompt is ignored
		sender.get(0).answer(PromptResponse.endTurn());
		assertThat(two.state()).isEqualTo(State.RUNNING);
		assertThat(sender.sent).hasSize(2);
	}

	@Test
	void aSenderThatThrowsFailsTheTurn() {
		IllegalStateException failure = new IllegalStateException("not initialized");
		AcpTurnQueue queue = new AcpTurnQueue((request, identity, stop, done) -> {
			throw failure;
		}, 4, recorder);

		QueuedTurn turn = queue.submit(prompt("s1", "bob", "one"));

		assertThat(turn.state()).isEqualTo(State.FAILED);
		assertThatThrownBy(() -> turn.response().join()).hasCause(failure);
		assertThat(queue.turns("s1")).isEmpty();
	}

	@Test
	void manyTurnsThatFailWhileBeingSentDoNotGrowTheStack() {
		int turns = 20_000;
		List<QueuedTurn> submitted = new ArrayList<>();
		FakeSender first = new FakeSender();
		AcpTurnQueue queue = new AcpTurnQueue((request, identity, stop, done) -> {
			if (first.sent.isEmpty()) {
				first.send(request, identity, stop, done);
			}
			else {
				done.failed(new IllegalStateException("refused at once"));
			}
		}, turns, new TurnListener() {
		});
		for (int i = 0; i < turns; i++) {
			submitted.add(queue.submit(prompt("s1", "bob", "turn " + i)));
		}

		first.get(0).answer(PromptResponse.endTurn());

		assertThat(submitted.subList(1, turns)).allSatisfy(turn -> assertThat(turn.state()).isEqualTo(State.FAILED));
		assertThat(queue.turns("s1")).isEmpty();
	}

	@Test
	void cancelAllRemovesTheWaitingTurnsStopsTheRunningOneAndKeepsTheSessionOpen() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn three = queue.submit(prompt("s1", "bob", "three"));
		QueuedTurn other = queue.submit(prompt("s2", "carol", "other"));

		assertThat(queue.cancelAll("s1")).isEqualTo(2);

		assertThat(two.response()).isCancelled();
		assertThat(three.response()).isCancelled();
		assertThat(sender.get(0).stop().isCancelled()).isTrue();
		assertThat(sender.get(1).stop().isCancelled()).isFalse();
		assertThat(other.state()).isEqualTo(State.RUNNING);
		assertThat(queue.cancelAll("s1")).isZero();
		assertThat(queue.cancelAll("unknown")).isZero();

		QueuedTurn four = queue.submit(prompt("s1", "alice", "four"));
		assertThat(four.state()).isEqualTo(State.WAITING);
		sender.get(0).answer(PromptResponse.cancelled());
		assertThat(one.response()).isCompletedWithValue(PromptResponse.cancelled());
		assertThat(four.state()).isEqualTo(State.RUNNING);
	}

	@Test
	void cancelRunningStopsTheRunningTurnAndLeavesTheWaitingOnesQueued() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn other = queue.submit(prompt("s2", "carol", "other"));

		assertThat(queue.cancelRunning("s1")).isTrue();

		assertThat(sender.get(0).stop().isCancelled()).isTrue();
		assertThat(one.state()).isEqualTo(State.RUNNING);
		assertThat(one.response()).isNotDone();
		assertThat(two.state()).isEqualTo(State.WAITING);
		assertThat(queue.turns("s1")).containsExactly(one, two);
		assertThat(sender.get(1).stop().isCancelled()).as("another session's turn").isFalse();
		assertThat(other.state()).isEqualTo(State.RUNNING);
		// asked again: still running, nothing more to send
		assertThat(queue.cancelRunning("s1")).isTrue();
		assertThat(one.cancel()).isFalse();

		sender.get(0).answer(PromptResponse.cancelled());

		assertThat(one.response()).isCompletedWithValue(PromptResponse.cancelled());
		assertThat(two.state()).isEqualTo(State.RUNNING);
		assertThat(sender.sent).hasSize(3);
		assertThat(sender.get(2).stop().isCancelled()).isFalse();
		assertThat(events).containsSubsequence("finished one COMPLETED", "started two");
	}

	@Test
	void cancelRunningWithoutARunningTurnStopsNothing() {
		AcpTurnQueue queue = queue(4);
		assertThat(queue.cancelRunning("unknown")).isFalse();
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		List<Boolean> whileEnding = new CopyOnWriteArrayList<>();
		one.response().whenComplete((response, error) -> whileEnding.add(queue.cancelRunning("s1")));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(whileEnding).as("the turn is ending, the next has not started").containsExactly(false);
		assertThat(sender.get(0).stop().isCancelled()).isFalse();
		assertThat(two.state()).isEqualTo(State.RUNNING);
		sender.get(1).answer(PromptResponse.endTurn());
		assertThat(queue.cancelRunning("s1")).isFalse();
		assertThat(sender.get(1).stop().isCancelled()).isFalse();
	}

	@Test
	void closeCancelsTheWaitingTurnsAtOnceStopsTheRunningOnesAndRefusesNewTurns() {
		AcpTurnQueue queue = queue(4);
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));
		QueuedTurn other = queue.submit(prompt("s2", "carol", "other"));
		assertThat(queue.isClosed()).isFalse();

		queue.close();

		assertThat(queue.isClosed()).isTrue();
		assertThat(two.state()).isEqualTo(State.CANCELLED);
		assertThatThrownBy(() -> two.response().join()).isInstanceOf(CancellationException.class)
			.hasMessage("The turn queue closed before the turn started");
		assertThat(sender.get(0).stop().isCancelled()).isTrue();
		assertThat(sender.get(1).stop().isCancelled()).isTrue();
		assertThatThrownBy(() -> queue.submit(prompt("s1", "bob", "late"))).isInstanceOf(IllegalStateException.class)
			.hasMessage("The turn queue is closed");
		queue.close();

		sender.get(0).answer(PromptResponse.cancelled());
		sender.get(1).answer(PromptResponse.cancelled());
		assertThat(one.response()).isCompletedWithValue(PromptResponse.cancelled());
		assertThat(other.response()).isCompletedWithValue(PromptResponse.cancelled());
		assertThat(sender.sent).hasSize(2);
		assertThat(queue.turns("s1")).isEmpty();
		assertThat(queue.waitingTurns("s1")).isZero();
	}

	@Test
	void aListenerThatThrowsDoesNotStopTheQueue() {
		AcpTurnQueue queue = new AcpTurnQueue(sender, 4, new TurnListener() {

			@Override
			public void turnStarted(QueuedTurn turn) {
				throw new IllegalStateException("listener bug");
			}

		});
		QueuedTurn one = queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = queue.submit(prompt("s1", "alice", "two"));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(one.response()).isCompleted();
		assertThat(two.state()).isEqualTo(State.RUNNING);
	}

	@Test
	void aListenerMayCallTheQueue() {
		List<Integer> waitingWhenStarted = new CopyOnWriteArrayList<>();
		AcpTurnQueue[] holder = new AcpTurnQueue[1];
		holder[0] = new AcpTurnQueue(sender, 4, new TurnListener() {

			@Override
			public void turnStarted(QueuedTurn turn) {
				waitingWhenStarted.add(holder[0].waitingTurns(turn.sessionId()));
			}

		});
		holder[0].submit(prompt("s1", "bob", "one"));
		holder[0].submit(prompt("s1", "alice", "two"));
		holder[0].submit(prompt("s1", "bob", "three"));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(waitingWhenStarted).containsExactly(0, 1);
	}

	@Test
	void aSuppliedRequestIsBuiltWhenItsTurnStartsAndSentAsBuilt() {
		List<String> said = new CopyOnWriteArrayList<>(List.of("carol: hello"));
		AtomicInteger built = new AtomicInteger();
		List<PromptRequest> seenByListener = new CopyOnWriteArrayList<>();
		AcpTurnQueue listened = new AcpTurnQueue(sender, 4, new TurnListener() {

			@Override
			public void turnStarted(QueuedTurn turn) {
				seenByListener.add(turn.request().orElseThrow());
			}

		});
		QueuedTurn one = listened.submit(prompt("s1", "bob", "one"));
		QueuedTurn two = listened.submit("s1", new AcpCaller("alice"), () -> {
			built.incrementAndGet();
			return prompt("s1", "alice", String.join(" | ", said));
		});

		assertThat(two.state()).isEqualTo(State.WAITING);
		assertThat(two.request()).isEmpty();
		assertThat(two.caller()).contains(new AcpCaller("alice"));
		assertThat(two).hasToString("QueuedTurn[session=s1, caller=alice, state=WAITING]");
		assertThat(built).hasValue(0);
		said.add("dave: the photos arrived");

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(built).hasValue(1);
		assertThat(two.state()).isEqualTo(State.RUNNING);
		assertThat(two.request()).containsSame(sender.get(1).request());
		assertThat(text(sender.get(1).request())).isEqualTo("carol: hello | dave: the photos arrived");
		assertThat(seenByListener).containsExactly(one.request().orElseThrow(), sender.get(1).request());
		sender.get(1).answer(PromptResponse.endTurn());
		assertThat(two.response()).isCompletedWithValue(PromptResponse.endTurn());
		assertThat(built).hasValue(1);
		assertThat(listened.turns("s1")).isEmpty();
	}

	@Test
	void aSuppliedTurnForAnIdleSessionIsBuiltAndSentAtOnce() {
		AcpTurnQueue queue = queue(4);
		PromptRequest request = prompt("s1", "bob", "now");

		QueuedTurn turn = queue.submit("s1", () -> request);

		assertThat(turn.state()).isEqualTo(State.RUNNING);
		assertThat(turn.caller()).isEmpty();
		assertThat(sender.get(0).request()).isSameAs(request);
		assertThat(events).containsExactly("started now");
	}

	@Test
	void theCallerOnTheWireIsTheBuiltRequestsNotTheDisplayCaller() {
		AcpTurnQueue queue = queue(4);

		QueuedTurn turn = queue.submit("s1", new AcpCaller("bob"), () -> prompt("s1", "alice", "hi"));

		assertThat(turn.caller()).contains(new AcpCaller("bob"));
		assertThat(AcpCaller.fromMeta(sender.get(0).request().meta())).contains(new AcpCaller("alice"));
	}

	@Test
	void aSupplierThatThrowsFailsItsTurnSendsNothingAndTheNextStarts() {
		AcpTurnQueue queue = queue(4);
		queue.submit(prompt("s1", "bob", "one"));
		IllegalStateException failure = new IllegalStateException("conversation gone");
		QueuedTurn broken = queue.submit("s1", new AcpCaller("alice"), () -> {
			throw failure;
		});
		QueuedTurn three = queue.submit(prompt("s1", "bob", "three"));

		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(broken.state()).isEqualTo(State.FAILED);
		assertThat(broken.request()).isEmpty();
		assertThatThrownBy(() -> broken.response().join()).hasCause(failure);
		assertThat(sender.requests()).containsExactly(prompt("s1", "bob", "one"), three.request().orElseThrow());
		assertThat(events).containsSubsequence("started unbuilt alice", "finished unbuilt alice FAILED", "started three");
	}

	@Test
	void aSupplierThatReturnsNullFailsItsTurn() {
		AcpTurnQueue queue = queue(4);

		QueuedTurn turn = queue.submit("s1", () -> null);

		assertThat(turn.state()).isEqualTo(State.FAILED);
		assertThatThrownBy(() -> turn.response().join()).hasCauseInstanceOf(IllegalStateException.class)
			.hasMessageContaining("The request supplier for session s1 returned null");
		assertThat(sender.sent).isEmpty();
		assertThat(queue.turns("s1")).isEmpty();
	}

	@Test
	void aSuppliedRequestForAnotherSessionFailsItsTurn() {
		AcpTurnQueue queue = queue(4);

		QueuedTurn turn = queue.submit("s1", () -> prompt("s2", "bob", "elsewhere"));

		assertThat(turn.state()).isEqualTo(State.FAILED);
		assertThat(turn.request()).isEmpty();
		assertThatThrownBy(() -> turn.response().join()).hasCauseInstanceOf(IllegalStateException.class)
			.hasMessageContaining("The request supplier for session s1 built a request for session s2");
		assertThat(sender.sent).isEmpty();
	}

	@Test
	void aSuppliedTurnCancelledBeforeItStartsIsNeverBuilt() {
		AcpTurnQueue queue = queue(4);
		AtomicInteger built = new AtomicInteger();
		queue.submit(prompt("s1", "bob", "one"));
		QueuedTurn later = queue.submit("s1", new AcpCaller("alice"), () -> {
			built.incrementAndGet();
			return prompt("s1", "alice", "two");
		});

		assertThat(later.cancel()).isTrue();
		sender.get(0).answer(PromptResponse.endTurn());

		assertThat(built).hasValue(0);
		assertThat(later.request()).isEmpty();
		assertThat(later.response()).isCancelled();
		assertThat(sender.sent).hasSize(1);
	}

	@Test
	void suppliedTurnsCountAgainstTheBound() {
		AcpTurnQueue queue = queue(1);
		queue.submit(prompt("s1", "bob", "running"));
		queue.submit("s1", () -> prompt("s1", "alice", "waiting"));

		assertThatThrownBy(() -> queue.submit("s1", () -> prompt("s1", "carol", "refused")))
			.isInstanceOf(TurnQueueFullException.class);
	}

	@Test
	void argumentsAreChecked() {
		AcpTurnQueue queue = queue(4);
		assertThatThrownBy(() -> queue.submit(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> queue.submit(new PromptRequest(" ", List.of())))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> queue.submit(" ", () -> prompt("s1", "bob", "x")))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> queue.submit("s1", new AcpCaller("bob"), null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpTurnQueue.builder((AcpAsyncClient) null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpTurnQueue.builder((AcpSyncClient) null))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
