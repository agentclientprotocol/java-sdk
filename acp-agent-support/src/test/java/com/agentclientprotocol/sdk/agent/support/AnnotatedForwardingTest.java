/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.support;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.forward.AcpForwarder;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.AgentMessageChunk;
import com.agentclientprotocol.sdk.spec.AcpSchema.InitializeResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An annotated agent that is the client of another agent forwards the downstream turn with an
 * {@link AcpForwarder} from its {@code @Prompt} method: the upstream client sees the downstream
 * chunks and permission request with the turn's caller, and the downstream agent gets the answerer.
 */
class AnnotatedForwardingTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	private static final AcpCaller ALICE = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

	private final InMemoryTransportPair upstreamPair = InMemoryTransportPair.create();

	private final InMemoryTransportPair downstreamPair = InMemoryTransportPair.create();

	private AcpAgentSupport agentSupport;

	@AfterEach
	void tearDown() {
		if (agentSupport != null) {
			agentSupport.close();
		}
		upstreamPair.closeGracefully().block(TIMEOUT);
		downstreamPair.closeGracefully().block(TIMEOUT);
	}

	/** Forwards each turn of upstream session X to downstream session d-X. */
	@com.agentclientprotocol.sdk.annotation.AcpAgent
	static class ForwardingAgent {

		private final AcpForwarder forwarder;

		private final AcpSyncClient downstream;

		ForwardingAgent(AcpForwarder forwarder, AcpSyncClient downstream) {
			this.forwarder = forwarder;
			this.downstream = downstream;
		}

		@Prompt
		PromptResponse prompt(PromptRequest request, SyncPromptContext context) {
			return forwarder.forward(context, downstream,
					new PromptRequest("d-" + request.sessionId(), request.prompt()));
		}

	}

	@Test
	void anAnnotatedAgentForwardsTheDownstreamTurn() {
		List<PromptRequest> downstreamPrompts = new CopyOnWriteArrayList<>();
		List<RequestPermissionResponse> downstreamAnswers = new CopyOnWriteArrayList<>();
		AcpAgent.async(downstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(InitializeResponse.ok()))
			.promptHandler((request, context) -> {
				downstreamPrompts.add(request);
				return context.sendMessage("Reading the claim")
					.then(context.client()
						.requestPermission(new RequestPermissionRequest(request.sessionId(),
								new ToolCallUpdate("t1", "Approve the payout", ToolKind.EDIT, ToolCallStatus.PENDING),
								List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE)))))
					.doOnNext(downstreamAnswers::add)
					.thenReturn(PromptResponse.endTurn());
			})
			.build()
			.start()
			.block(TIMEOUT);
		AcpForwarder forwarder = AcpForwarder.create();
		AcpSyncClient downstream = AcpClient.sync(downstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(forwarder.syncSessionUpdateHandler())
			.requestPermissionHandler(forwarder.syncRequestPermissionHandler())
			.build();
		downstream.initialize();
		agentSupport = AcpAgentSupport.create(new ForwardingAgent(forwarder, downstream))
			.transport(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.build();
		agentSupport.start();
		List<String> upstreamUpdates = new CopyOnWriteArrayList<>();
		List<RequestPermissionRequest> upstreamPermissions = new CopyOnWriteArrayList<>();
		AcpAsyncClient client = AcpClient.async(upstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(notification -> Mono.fromRunnable(() -> {
				if (notification.update() instanceof AgentMessageChunk chunk
						&& chunk.content() instanceof TextContent text) {
					upstreamUpdates.add(notification.sessionId() + "|" + text.text());
				}
			}))
			.requestPermissionHandler(request -> {
				upstreamPermissions.add(request);
				return Mono.just(new RequestPermissionResponse(new PermissionSelected("allow"), ALICE.addToMeta(null)));
			})
			.build();
		client.initialize().block(TIMEOUT);

		PromptResponse response = client
			.prompt(new PromptRequest("u1", List.of(new TextContent("check claim 42")), BOB.addToMeta(null)))
			.block(TIMEOUT);

		assertThat(response).isEqualTo(PromptResponse.endTurn());
		assertThat(upstreamUpdates).containsExactly("u1|Reading the claim");
		assertThat(upstreamPermissions).singleElement().satisfies(request -> {
			assertThat(request.sessionId()).isEqualTo("u1");
			assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB);
		});
		assertThat(downstreamAnswers).singleElement()
			.satisfies(answer -> assertThat(AcpCaller.fromMeta(answer.meta())).contains(ALICE));
		assertThat(downstreamPrompts).singleElement()
			.satisfies(request -> assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB));
		client.closeGracefully().block(TIMEOUT);
		downstream.closeGracefully();
	}

}
