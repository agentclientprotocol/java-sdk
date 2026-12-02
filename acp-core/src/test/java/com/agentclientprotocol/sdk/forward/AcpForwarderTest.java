/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.forward;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

import ch.qos.logback.classic.Level;
import com.agentclientprotocol.sdk.CapturedLogs;
import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpAsyncAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.agent.PromptContext;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.AgentMessageChunk;
import com.agentclientprotocol.sdk.spec.AcpSchema.InitializeResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionCancelled;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.Plan;
import com.agentclientprotocol.sdk.spec.AcpSchema.PlanEntry;
import com.agentclientprotocol.sdk.spec.AcpSchema.PlanEntryPriority;
import com.agentclientprotocol.sdk.spec.AcpSchema.PlanEntryStatus;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionNotification;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.StopReason;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCall;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdateNotification;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An upstream agent that is the client of a downstream agent, both real agents in process: the
 * upstream client sees the downstream turn, in order, as the upstream turn's; the downstream
 * permission request reaches the upstream client with the upstream turn's caller, and the answer
 * reaches the downstream agent with the answerer's; the downstream prompt carries the upstream
 * caller; updates and permission requests between turns, concurrent sessions, and cancellation.
 */
class AcpForwarderTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	private static final AcpCaller ALICE = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

	private final InMemoryTransportPair upstreamPair = InMemoryTransportPair.create();

	private final InMemoryTransportPair downstreamPair = InMemoryTransportPair.create();

	/** What the upstream client received, as "session|update". */
	private final List<String> upstreamUpdates = new CopyOnWriteArrayList<>();

	private final List<RequestPermissionRequest> upstreamPermissions = new CopyOnWriteArrayList<>();

	private final List<PromptRequest> downstreamPrompts = new CopyOnWriteArrayList<>();

	/** What each {@code forward} call returned to the upstream agent: the downstream answers. */
	private final List<PromptResponse> forwardedAnswers = new CopyOnWriteArrayList<>();

	/** What the downstream agent does in a turn. */
	private volatile BiFunction<PromptRequest, PromptContext, Mono<PromptResponse>> downstreamTurn = (request,
			context) -> Mono.just(PromptResponse.endTurn());

	private AcpAsyncAgent downstreamAgent;

	@AfterEach
	void close() {
		upstreamPair.closeGracefully().block(TIMEOUT);
		downstreamPair.closeGracefully().block(TIMEOUT);
	}

	// ---------------------------------------------------------------------------------------------
	// The downstream agent and the upstream client, shared by the asynchronous and synchronous tests
	// ---------------------------------------------------------------------------------------------

	private void startDownstreamAgent() {
		downstreamAgent = AcpAgent.async(downstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> {
				downstreamPrompts.add(request);
				return downstreamTurn.apply(request, context);
			})
			.build();
		downstreamAgent.start().block(TIMEOUT);
	}

	/** The upstream client; Alice answers its permission requests with the first option. */
	private AcpAsyncClient upstreamClient(CancellationSignal stopOnFirstUpdate) {
		AcpAsyncClient client = AcpClient.async(upstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(notification -> Mono.fromRunnable(() -> {
				upstreamUpdates.add(notification.sessionId() + "|" + describe(notification.update()));
				stopOnFirstUpdate.cancel();
			}))
			.requestPermissionHandler(request -> {
				upstreamPermissions.add(request);
				return Mono.just(new RequestPermissionResponse(
						new PermissionSelected(request.options().get(0).optionId()), ALICE.addToMeta(null)));
			})
			.build();
		client.initialize().block(TIMEOUT);
		return client;
	}

	private AcpAsyncClient upstreamClient() {
		return upstreamClient(new CancellationSignal());
	}

	/** The downstream client, with the forwarder's asynchronous handlers. */
	private AcpAsyncClient downstreamClient(AcpForwarder forwarder) {
		AcpAsyncClient client = AcpClient.async(downstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(forwarder.sessionUpdateHandler())
			.requestPermissionHandler(forwarder.requestPermissionHandler())
			.build();
		client.initialize().block(TIMEOUT);
		return client;
	}

	/** The upstream agent: each turn of upstream session X is forwarded to downstream session d-X. */
	private void startUpstreamAgent(AcpForwarder forwarder, AcpAsyncClient downstream) {
		AcpAgent.async(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> forwarder
				.forward(context, downstream, new PromptRequest("d-" + request.sessionId(), request.prompt()))
				.doOnNext(forwardedAnswers::add))
			.build()
			.start()
			.block(TIMEOUT);
	}

	private AcpAsyncClient forwardingChain(AcpForwarder forwarder) {
		startDownstreamAgent();
		startUpstreamAgent(forwarder, downstreamClient(forwarder));
		return upstreamClient();
	}

	private static PromptRequest prompt(String sessionId, AcpCaller caller) {
		return new PromptRequest(sessionId, List.of(new TextContent("check claim 42")), caller.addToMeta(null));
	}

	// ---------------------------------------------------------------------------------------------
	// Asynchronous
	// ---------------------------------------------------------------------------------------------

	@Test
	void theUpstreamClientSeesTheDownstreamTurnInOrder() {
		downstreamTurn = (request, context) -> context.sendMessage("Reading the claim")
			.then(context.sendSessionUpdate(new ToolCall("tool_call", "t1", "Read claim", null, ToolKind.READ,
					ToolCallStatus.PENDING, null, null, null, null, null)))
			.then(context.sendSessionUpdate(new Plan(List.of(new PlanEntry("Check the policy",
					PlanEntryPriority.HIGH, PlanEntryStatus.PENDING)))))
			.then(context.sendSessionUpdate(new ToolCallUpdateNotification("tool_call_update", "t1", null, null,
					null, ToolCallStatus.COMPLETED, null, null, null, null, null)))
			.then(context.sendMessage("The claim is covered"))
			.thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.create());

		PromptResponse response = client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(response.stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(upstreamUpdates).containsExactly("u1|message:Reading the claim", "u1|tool_call:t1:pending",
				"u1|plan:Check the policy", "u1|tool_call_update:t1:completed", "u1|message:The claim is covered");
		assertThat(downstreamPrompts).singleElement().satisfies(request -> {
			assertThat(request.sessionId()).isEqualTo("d-u1");
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void aPermissionRequestGoesUpWithTheTurnsCallerAndTheAnswerComesDownWithTheAnswerers() {
		List<RequestPermissionResponse> downstreamAnswers = new CopyOnWriteArrayList<>();
		AcpCaller namedByDownstream = new AcpCaller("claude-code");
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1",
					namedByDownstream.addToMeta(Map.of("traceparent", "00-abc"))))
			.doOnNext(downstreamAnswers::add)
			.thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.create());

		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(upstreamPermissions).singleElement().satisfies(request -> {
			assertThat(request.sessionId()).isEqualTo("u1");
			assertThat(request.toolCall().toolCallId()).isEqualTo("t1");
			assertThat(request.options()).extracting(PermissionOption::optionId).containsExactly("allow", "deny");
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
			assertThat(request.meta()).containsEntry("traceparent", "00-abc");
		});
		assertThat(downstreamAnswers).singleElement().satisfies(answer -> {
			assertThat(answer.outcome()).isEqualTo(new PermissionSelected("allow"));
			assertThat(AcpCaller.fromMeta(answer.meta())).contains(ALICE);
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void twoConcurrentSessionsDoNotCrossWires() {
		downstreamTurn = (request, context) -> {
			String session = request.sessionId();
			// d-u1 names only a caller, d-u2 no _meta at all: both reach the client with Bob or Carol.
			Map<String, Object> meta = session.equals("d-u1") ? new AcpCaller("claude-code").addToMeta(null) : null;
			Mono<Void> chunks = Mono.empty();
			for (int i = 0; i < 5; i++) {
				String text = session + ":" + i;
				chunks = chunks.then(Mono.delay(Duration.ofMillis(3))).then(context.sendMessage(text));
			}
			return chunks.then(context.client().requestPermission(permission(session, session + "-tool", meta)))
				.thenReturn(PromptResponse.endTurn());
		};
		AcpAsyncClient client = forwardingChain(AcpForwarder.create());
		AcpCaller carol = new AcpCaller("carol");

		Mono.zip(client.prompt(prompt("u1", BOB)), client.prompt(prompt("u2", carol))).block(TIMEOUT);

		assertThat(upstreamUpdates).filteredOn(update -> update.startsWith("u1|"))
			.containsExactly("u1|message:d-u1:0", "u1|message:d-u1:1", "u1|message:d-u1:2", "u1|message:d-u1:3",
					"u1|message:d-u1:4");
		assertThat(upstreamUpdates).filteredOn(update -> update.startsWith("u2|"))
			.containsExactly("u2|message:d-u2:0", "u2|message:d-u2:1", "u2|message:d-u2:2", "u2|message:d-u2:3",
					"u2|message:d-u2:4");
		assertThat(upstreamUpdates).hasSize(10);
		assertThat(upstreamPermissions).hasSize(2).allSatisfy(request -> {
			String upstreamSession = request.sessionId();
			assertThat(request.toolCall().toolCallId()).isEqualTo("d-" + upstreamSession + "-tool");
			assertThat(AcpCaller.fromMeta(request.meta())).contains(upstreamSession.equals("u1") ? BOB : carol);
			assertThat(request.meta()).containsOnlyKeys(AcpCaller.META_KEY);
		});
		assertThat(downstreamPrompts).hasSize(2)
			.allSatisfy(request -> assertThat(AcpCaller.fromMeta(request.meta()))
				.contains(request.sessionId().equals("d-u1") ? BOB : carol));
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void anUpdateBetweenTurnsGoesToTheCallbackAndAPermissionRequestIsCancelled() {
		List<SessionNotification> outOfTurn = new CopyOnWriteArrayList<>();
		downstreamTurn = (request, context) -> context.sendMessage("in turn").thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.create(outOfTurn::add));
		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		downstreamAgent.sendSessionUpdate("d-u1", new AgentMessageChunk(new TextContent("after the turn")))
			.block(TIMEOUT);
		RequestPermissionResponse answer;
		try (CapturedLogs logs = CapturedLogs.open()) {
			answer = downstreamAgent.requestPermission(permission("d-u1", "t9", null)).block(TIMEOUT);
			assertThat(logs.events()).anySatisfy(event -> {
				assertThat(event.getLevel()).isEqualTo(Level.WARN);
				assertThat(event.getFormattedMessage()).contains("d-u1").contains("cancelled");
			});
		}
		// Notifications are handled in order, so the next turn's answer follows the update above.
		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(answer.outcome()).isInstanceOf(PermissionCancelled.class);
		assertThat(upstreamPermissions).isEmpty();
		assertThat(outOfTurn).singleElement().satisfies(notification -> {
			assertThat(notification.sessionId()).isEqualTo("d-u1");
			assertThat(describe(notification.update())).isEqualTo("message:after the turn");
		});
		assertThat(upstreamUpdates).containsExactly("u1|message:in turn", "u1|message:in turn");
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void byDefaultAnUpdateBetweenTurnsIsDropped() throws InterruptedException {
		downstreamTurn = (request, context) -> context.sendMessage("in turn").thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.create());

		// A send returns once the update is queued; wait until the forwarder has dropped it, so it
		// is handled between turns and not during the next one.
		ch.qos.logback.classic.Logger forwarderLogger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
			.getLogger(AcpForwarder.class);
		Level level = forwarderLogger.getLevel();
		forwarderLogger.setLevel(Level.DEBUG);
		try (CapturedLogs logs = CapturedLogs.open()) {
			downstreamAgent.sendSessionUpdate("d-u1", new AgentMessageChunk(new TextContent("before the turn")))
				.block(TIMEOUT);
			assertThat(logs.await(event -> event.getFormattedMessage().startsWith("Dropped")
					&& event.getFormattedMessage().contains("d-u1"), TIMEOUT))
				.isTrue();
		}
		finally {
			forwarderLogger.setLevel(level);
		}
		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(upstreamUpdates).containsExactly("u1|message:in turn");
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void cancellingTheUpstreamTurnCancelsTheDownstreamTurn() {
		AtomicBoolean downstreamCancelled = new AtomicBoolean();
		downstreamTurn = (request, context) -> context.sendMessage("started")
			.then(context.whenCancelled())
			.then(Mono.fromRunnable(() -> downstreamCancelled.set(context.isCancelled())))
			.thenReturn(PromptResponse.cancelled());
		AcpForwarder forwarder = AcpForwarder.create();
		startDownstreamAgent();
		startUpstreamAgent(forwarder, downstreamClient(forwarder));
		CancellationSignal stop = new CancellationSignal();
		AcpAsyncClient client = upstreamClient(stop);

		PromptResponse response = client.prompt(prompt("u1", BOB), stop).block(TIMEOUT);

		assertThat(response.stopReason()).isEqualTo(StopReason.CANCELLED);
		assertThat(downstreamCancelled).isTrue();
		assertThat(upstreamUpdates).containsExactly("u1|message:started");
		client.closeGracefully().block(TIMEOUT);
	}

	// ACP v1, prompt turn, Cancellation: the upstream client sends session/cancel before it answers the
	// pending permission request cancelled, so the downstream agent learns of the cancel first too
	@Test
	void cancellingWhileTheUpstreamClientIsAskedForPermissionEndsTheForwardedTurnCancelled() throws Exception {
		List<String> downstreamAnswers = new CopyOnWriteArrayList<>();
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", null))
			.doOnNext(answer -> downstreamAnswers.add(answer.outcome().getClass().getSimpleName()
					+ (context.isCancelled() ? " after the cancel" : " before any cancel")))
			// like a CLI, it carries on once answered
			.thenReturn(PromptResponse.endTurn());
		AcpForwarder forwarder = AcpForwarder.create();
		startDownstreamAgent();
		startUpstreamAgent(forwarder, downstreamClient(forwarder));
		CountDownLatch asked = new CountDownLatch(1);
		AcpAsyncClient client = AcpClient.async(upstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			// the person is still looking at the dialog when the turn is stopped
			.requestPermissionHandler(request -> {
				asked.countDown();
				return Mono.never();
			})
			.build();
		client.initialize().block(TIMEOUT);
		CancellationSignal stop = new CancellationSignal();
		Mono<PromptResponse> turn = client.prompt(prompt("u1", BOB), stop).cache();
		turn.subscribe(response -> {
		}, error -> {
		});
		assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();

		stop.cancel();

		assertThat(turn.block(TIMEOUT).stopReason()).isEqualTo(StopReason.CANCELLED);
		assertThat(forwardedAnswers).extracting(PromptResponse::stopReason).containsExactly(StopReason.CANCELLED);
		assertThat(downstreamAnswers).containsExactly("PermissionCancelled after the cancel");
		client.closeGracefully().block(TIMEOUT);
	}

	/**
	 * By default a downstream agent cannot put its own keys into what goes up: a CLI must not be
	 * able to forge a key the upstream client reads as the application's own, such as an approval.
	 * Only W3C trace context, which the spec reserves at the root of {@code _meta}, crosses.
	 */
	@Test
	void byDefaultOnlyTraceContextGoesUpFromADownstreamPermissionRequest() {
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", new AcpCaller("claude-code").addToMeta(Map.of(
					"traceparent", "00-abc", "tracestate", "vendor=1", "baggage", "k=v",
					"claimsdesk/approval", Map.of("amount", "1000000"), "anything", "else"))))
			.thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.create());

		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(upstreamPermissions).singleElement().satisfies(request -> {
			assertThat(request.meta()).containsOnlyKeys("traceparent", "tracestate", "baggage", AcpCaller.META_KEY);
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void passingEverythingUpIsAnExplicitChoice() {
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", Map.of("tool/detail", "rm -rf build")))
			.thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.builder().upstreamMeta(UnaryOperator.identity()).build());

		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(upstreamPermissions).singleElement()
			.satisfies(request -> assertThat(request.meta()).containsEntry("tool/detail", "rm -rf build"));
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void onlyKeysKeepsThoseKeysAndNothingElse() {
		assertThat(AcpForwarder.onlyKeys("a", "b").apply(Map.of("a", 1, "b", 2, "c", 3))).containsOnlyKeys("a", "b");
		assertThat(AcpForwarder.onlyKeys().apply(Map.of("a", 1))).isEmpty();
		assertThatThrownBy(() -> AcpForwarder.onlyKeys((String[]) null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void anUpstreamMetaFilterChangesWhatAPermissionRequestCarriesUp() {
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", new AcpCaller("claude-code")
				.addToMeta(Map.of("traceparent", "00-abc", "claimsdesk/approval", Map.of("amount", "1000000")))))
			.thenReturn(PromptResponse.endTurn());
		List<Map<String, Object>> seen = new CopyOnWriteArrayList<>();
		AcpForwarder forwarder = AcpForwarder.builder().upstreamMeta(meta -> {
			seen.add(meta);
			return AcpForwarder.withoutKeys("claimsdesk/approval").apply(meta);
		}).build();
		AcpAsyncClient client = forwardingChain(forwarder);

		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(seen).singleElement()
			.satisfies(meta -> assertThat(meta).containsOnlyKeys("traceparent", "claimsdesk/approval"));
		assertThat(upstreamPermissions).singleElement().satisfies(request -> {
			assertThat(request.meta()).containsOnlyKeys("traceparent", AcpCaller.META_KEY);
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void aDownstreamMetaFilterChangesWhatThePromptAndThePermissionAnswerCarryDown() {
		List<RequestPermissionResponse> downstreamAnswers = new CopyOnWriteArrayList<>();
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", null))
			.doOnNext(downstreamAnswers::add)
			.thenReturn(PromptResponse.endTurn());
		AcpForwarder forwarder = AcpForwarder.builder()
			.downstreamMeta(meta -> {
				Map<String, Object> kept = new LinkedHashMap<>(AcpForwarder.withoutKeys("internal").apply(meta));
				// the caller entry is the forwarder's: one set here is not sent
				kept.put(AcpCaller.META_KEY, new AcpCaller("mallory").addToMeta(null).get(AcpCaller.META_KEY));
				return kept;
			})
			.build();
		startDownstreamAgent();
		AcpAsyncClient downstream = downstreamClient(forwarder);
		// this upstream agent passes the upstream prompt's _meta on
		AcpAgent.async(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> forwarder.forward(context, downstream,
					new PromptRequest("d-" + request.sessionId(), request.prompt(), request.meta())))
			.build()
			.start()
			.block(TIMEOUT);
		AcpAsyncClient client = AcpClient.async(upstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.requestPermissionHandler(request -> Mono.just(new RequestPermissionResponse(new PermissionSelected("allow"),
					ALICE.addToMeta(Map.of("internal", "x", "traceparent", "00-def")))))
			.build();
		client.initialize().block(TIMEOUT);

		client.prompt(new PromptRequest("u1", List.of(new TextContent("check claim 42")),
				BOB.addToMeta(Map.of("internal", "y", "claim", "42"))))
			.block(TIMEOUT);

		assertThat(downstreamPrompts).singleElement().satisfies(request -> {
			assertThat(request.meta()).containsOnlyKeys("claim", AcpCaller.META_KEY);
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
		});
		assertThat(downstreamAnswers).singleElement().satisfies(answer -> {
			assertThat(answer.outcome()).isEqualTo(new PermissionSelected("allow"));
			assertThat(answer.meta()).containsOnlyKeys("traceparent", AcpCaller.META_KEY);
			assertThat(AcpCaller.fromMeta(answer.meta())).contains(ALICE);
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void withoutKeysRemovesOnlyThoseKeysAndAFilterThatEmptiesTheMetaSendsNone() {
		assertThat(AcpForwarder.withoutKeys("a", "b").apply(Map.of("a", 1, "b", 2, "c", 3))).containsOnlyKeys("c");
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1", Map.of("only", "this")))
			.thenReturn(PromptResponse.endTurn());
		AcpAsyncClient client = forwardingChain(AcpForwarder.builder().upstreamMeta(meta -> Map.of()).build());

		client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		// only the caller the upstream turn adds is left
		assertThat(upstreamPermissions).singleElement()
			.satisfies(request -> assertThat(request.meta()).containsOnlyKeys(AcpCaller.META_KEY));
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void oneDownstreamSessionForwardsOneTurnAtATime() throws InterruptedException {
		Sinks.Empty<Void> release = Sinks.empty();
		CountDownLatch firstTurnStarted = new CountDownLatch(1);
		downstreamTurn = (request, context) -> Mono.fromRunnable(firstTurnStarted::countDown)
			.then(release.asMono())
			.thenReturn(PromptResponse.endTurn());
		AcpForwarder forwarder = AcpForwarder.create();
		startDownstreamAgent();
		AcpAsyncClient downstream = downstreamClient(forwarder);
		// Every upstream session shares one downstream session.
		AcpAgent.async(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> forwarder.forward(context, downstream,
					new PromptRequest("shared", request.prompt())))
			.build()
			.start()
			.block(TIMEOUT);
		AcpAsyncClient client = upstreamClient();

		Mono<PromptResponse> first = client.prompt(prompt("u1", BOB)).cache();
		first.subscribe();
		assertThat(firstTurnStarted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
		assertThatThrownBy(() -> client.prompt(prompt("u2", BOB)).block(TIMEOUT)).isInstanceOf(AcpError.class);
		release.tryEmitEmpty();

		assertThat(first.block(TIMEOUT).stopReason()).isEqualTo(StopReason.END_TURN);
		// Once the first turn has ended, the downstream session is free again.
		assertThat(client.prompt(prompt("u2", BOB)).block(TIMEOUT).stopReason()).isEqualTo(StopReason.END_TURN);
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void aPromptThatNamesItsCallerOrATurnWithoutOneIsSentAsGiven() {
		AcpCaller service = new AcpCaller("claims-service");
		Map<String, Object> traced = Map.of("traceparent", "00-t");
		// Without a caller in the turn, the downstream permission requests reach the client as sent.
		downstreamTurn = (request, context) -> context.client()
			.requestPermission(permission(request.sessionId(), "t1",
					request.sessionId().equals("d-anonymous") ? null : traced))
			.thenReturn(PromptResponse.endTurn());
		AcpForwarder forwarder = AcpForwarder.create();
		startDownstreamAgent();
		AcpAsyncClient downstream = downstreamClient(forwarder);
		AcpAgent.async(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> forwarder.forward(context, downstream,
					new PromptRequest("d-" + request.sessionId(), request.prompt(), switch (request.sessionId()) {
						case "named" -> service.addToMeta(null);
						case "traced" -> traced;
						default -> null;
					})))
			.build()
			.start()
			.block(TIMEOUT);
		AcpAsyncClient client = upstreamClient();

		client.prompt(prompt("named", BOB)).block(TIMEOUT);
		client.prompt(prompt("traced", BOB)).block(TIMEOUT);
		client.prompt(new PromptRequest("anonymous", List.of(new TextContent("hi")))).block(TIMEOUT);
		client.prompt(new PromptRequest("untraced", List.of(new TextContent("hi")))).block(TIMEOUT);

		assertThat(downstreamPrompts).hasSize(4);
		assertThat(AcpCaller.fromMeta(downstreamPrompts.get(0).meta())).contains(service);
		assertThat(downstreamPrompts.get(1).meta()).containsEntry("traceparent", "00-t")
			.containsEntry(AcpCaller.META_KEY, BOB.toMap());
		assertThat(downstreamPrompts.get(2).meta()).isNull();
		assertThat(downstreamPrompts.get(3).meta()).isNull();
		assertThat(upstreamPermissions).hasSize(4);
		assertThat(upstreamPermissions.get(2).meta()).isNull();
		assertThat(upstreamPermissions.get(3).meta()).isEqualTo(traced);
		client.closeGracefully().block(TIMEOUT);
	}

	// ---------------------------------------------------------------------------------------------
	// Synchronous
	// ---------------------------------------------------------------------------------------------

	/** A synchronous upstream agent forwarding through a synchronous downstream client. */
	private AcpSyncClient startSyncChain(AcpForwarder forwarder) {
		startDownstreamAgent();
		AcpSyncClient downstream = AcpClient.sync(downstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(forwarder.syncSessionUpdateHandler())
			.requestPermissionHandler(forwarder.syncRequestPermissionHandler())
			.build();
		downstream.initialize();
		AcpSyncAgent upstream = AcpAgent.sync(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> InitializeResponse.ok())
			.promptHandler((PromptRequest request, SyncPromptContext context) -> forwarder.forward(context,
					downstream, new PromptRequest("d-" + request.sessionId(), request.prompt())))
			.build();
		upstream.start();
		return downstream;
	}

	@Test
	void aSyncAgentForwardsThroughASyncClient() {
		List<RequestPermissionResponse> downstreamAnswers = new CopyOnWriteArrayList<>();
		downstreamTurn = (request, context) -> context.sendMessage("Reading the claim")
			.then(context.client()
				.requestPermission(permission(request.sessionId(), "t1", Map.of("traceparent", "00-def"))))
			.doOnNext(downstreamAnswers::add)
			.then(context.sendMessage("Done"))
			.thenReturn(PromptResponse.endTurn());
		startSyncChain(AcpForwarder.create());
		AcpAsyncClient client = upstreamClient();

		PromptResponse response = client.prompt(prompt("u1", BOB)).block(TIMEOUT);

		assertThat(response.stopReason()).isEqualTo(StopReason.END_TURN);
		assertThat(upstreamUpdates).containsExactly("u1|message:Reading the claim", "u1|message:Done");
		assertThat(upstreamPermissions).singleElement().satisfies(request -> {
			assertThat(request.sessionId()).isEqualTo("u1");
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
			assertThat(request.meta()).containsEntry("traceparent", "00-def");
		});
		assertThat(downstreamAnswers).singleElement()
			.satisfies(answer -> assertThat(AcpCaller.fromMeta(answer.meta())).contains(ALICE));
		assertThat(AcpCaller.fromMeta(downstreamPrompts.get(0).meta())).contains(BOB);
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void cancellingASyncUpstreamTurnCancelsTheDownstreamTurn() {
		AtomicBoolean downstreamCancelled = new AtomicBoolean();
		downstreamTurn = (request, context) -> context.sendMessage("started")
			.then(context.whenCancelled())
			.then(Mono.fromRunnable(() -> downstreamCancelled.set(context.isCancelled())))
			.thenReturn(PromptResponse.cancelled());
		startSyncChain(AcpForwarder.create());
		CancellationSignal stop = new CancellationSignal();
		AcpAsyncClient client = upstreamClient(stop);

		PromptResponse response = client.prompt(prompt("u1", BOB), stop).block(TIMEOUT);

		assertThat(response.stopReason()).isEqualTo(StopReason.CANCELLED);
		assertThat(downstreamCancelled).isTrue();
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void aSyncForwardOfABusyDownstreamSessionFailsAtOnce() throws InterruptedException {
		Sinks.Empty<Void> release = Sinks.empty();
		CountDownLatch firstTurnStarted = new CountDownLatch(1);
		downstreamTurn = (request, context) -> Mono.fromRunnable(firstTurnStarted::countDown)
			.then(release.asMono())
			.thenReturn(PromptResponse.endTurn());
		AcpForwarder forwarder = AcpForwarder.create();
		startDownstreamAgent();
		AcpSyncClient downstream = AcpClient.sync(downstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(forwarder.syncSessionUpdateHandler())
			.requestPermissionHandler(forwarder.syncRequestPermissionHandler())
			.build();
		downstream.initialize();
		List<Throwable> failures = new ArrayList<>();
		AcpAgent.sync(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> InitializeResponse.ok())
			.promptHandler((PromptRequest request, SyncPromptContext context) -> {
				try {
					return forwarder.forward(context, downstream, new PromptRequest("shared", request.prompt()));
				}
				catch (IllegalStateException busy) {
					failures.add(busy);
					return PromptResponse.refusal();
				}
			})
			.build()
			.start();
		AcpAsyncClient client = upstreamClient();

		Mono<PromptResponse> first = client.prompt(prompt("u1", BOB)).cache();
		first.subscribe();
		assertThat(firstTurnStarted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
		PromptResponse second = client.prompt(prompt("u2", BOB)).block(TIMEOUT);
		release.tryEmitEmpty();

		assertThat(second.stopReason()).isEqualTo(StopReason.REFUSAL);
		assertThat(failures).singleElement()
			.satisfies(failure -> assertThat(failure).hasMessageContaining("shared is already being forwarded"));
		assertThat(first.block(TIMEOUT).stopReason()).isEqualTo(StopReason.END_TURN);
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void argumentsAreChecked() {
		AcpForwarder forwarder = AcpForwarder.create();
		PromptRequest request = new PromptRequest("d1", List.of());
		assertThatThrownBy(() -> AcpForwarder.create(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpForwarder.builder().upstreamMeta(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpForwarder.builder().downstreamMeta(null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpForwarder.builder().audit(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpForwarder.withoutKeys((String[]) null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> forwarder.forward((PromptContext) null, null, request))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> forwarder.forward((SyncPromptContext) null, null, request))
			.isInstanceOf(IllegalArgumentException.class);
	}

	// ---------------------------------------------------------------------------------------------

	private static RequestPermissionRequest permission(String sessionId, String toolCallId,
			Map<String, Object> meta) {
		return new RequestPermissionRequest(sessionId,
				new ToolCallUpdate(toolCallId, "Approve the payout", ToolKind.EDIT, ToolCallStatus.PENDING),
				List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE),
						new PermissionOption("deny", "Deny", PermissionOptionKind.REJECT_ONCE)),
				meta);
	}

	private static String describe(SessionUpdate update) {
		if (update instanceof AgentMessageChunk chunk && chunk.content() instanceof TextContent text) {
			return "message:" + text.text();
		}
		if (update instanceof ToolCall call) {
			return "tool_call:" + call.toolCallId() + ":" + call.status().value();
		}
		if (update instanceof ToolCallUpdateNotification call) {
			return "tool_call_update:" + call.toolCallId() + ":" + call.status().value();
		}
		if (update instanceof Plan plan) {
			return "plan:" + plan.entries().get(0).content();
		}
		return update.getClass().getSimpleName();
	}

}
