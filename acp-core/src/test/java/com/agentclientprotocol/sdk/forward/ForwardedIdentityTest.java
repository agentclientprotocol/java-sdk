/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.forward;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The user behind an upstream turn reaches a downstream agent through {@link AcpForwarder}: the
 * caller derived from the user goes in the downstream prompt's {@code _meta} (what crosses into a
 * CLI's process), an in-process downstream agent also gets the identity itself, the person who
 * answers a forwarded permission request upstream is the downstream answerer, and the audit hears
 * of both.
 */
class ForwardedIdentityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpIdentity BOB = new AcpIdentity("bob", "https://idp.example", List.of("ROLE_ADJUSTER"),
			null);

	private static final AcpIdentity ALICE = AcpIdentity.of("alice");

	private final InMemoryTransportPair upstreamPair = InMemoryTransportPair.create();

	private final InMemoryTransportPair downstreamPair = InMemoryTransportPair.create();

	@AfterEach
	void close() {
		upstreamPair.closeGracefully().block(TIMEOUT);
		downstreamPair.closeGracefully().block(TIMEOUT);
	}

	@Test
	void theTurnsUserReachesTheDownstreamAgentAndTheAnswererComesBack() throws Exception {
		List<AcpForwarder.Event> audited = new CopyOnWriteArrayList<>();
		AcpForwarder forwarder = AcpForwarder.create(update -> {
		}, audited::add);
		AtomicReference<AcpIdentity> downstreamIdentity = new AtomicReference<>();
		AtomicReference<AcpCaller> downstreamCaller = new AtomicReference<>();
		AtomicReference<Attributed<RequestPermissionResponse>> downstreamAnswer = new AtomicReference<>();
		AcpAgent.sync(downstreamPair.agentTransport()).requestTimeout(TIMEOUT).promptHandler((request, context) -> {
			downstreamIdentity.set(context.getIdentity());
			downstreamCaller.set(context.getCaller());
			downstreamAnswer.set(context.client().requestPermissionAttributed(permission(request.sessionId())));
			return PromptResponse.endTurn();
		}).build().start();
		AcpSyncClient downstream = AcpClient.sync(downstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(forwarder.syncSessionUpdateHandler())
			.requestPermissionHandler(forwarder.syncRequestPermissionHandler())
			.build();
		downstream.initialize();
		String downstreamSession = downstream.newSession(new AcpSchema.NewSessionRequest("/work", List.of()))
			.sessionId();

		AcpAgent.sync(upstreamPair.agentTransport())
			.requestTimeout(TIMEOUT)
			.promptHandler((request, context) -> forwarder.forward(context, downstream,
					new PromptRequest(downstreamSession, request.prompt())))
			.build()
			.start();
		BlockingQueue<AcpReply<RequestPermissionResponse>> parked = new LinkedBlockingQueue<>();
		AcpSyncClient upstream = AcpClient.sync(upstreamPair.clientTransport())
			.requestTimeout(TIMEOUT)
			.requestPermissionHandler(permission -> {
				AcpReply<RequestPermissionResponse> reply = AcpReply.create();
				parked.add(reply);
				return reply.await();
			})
			.build();
		upstream.initialize();
		String upstreamSession = AcpIdentityContext.callAs(BOB,
				() -> upstream.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId());

		CompletableFuture<PromptResponse> turn = CompletableFuture.supplyAsync(() -> {
			try {
				return AcpIdentityContext.callAs(BOB, () -> upstream
					.prompt(new PromptRequest(upstreamSession, List.of(new TextContent("pay the claim")))));
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
		AcpReply<RequestPermissionResponse> reply = parked.poll(10, TimeUnit.SECONDS);
		assertThat(reply).isNotNull();
		AcpIdentityContext.runAs(ALICE, () -> reply.complete(new RequestPermissionResponse(new PermissionSelected("allow"))));
		turn.get(10, TimeUnit.SECONDS);

		assertThat(downstreamIdentity.get()).isEqualTo(BOB);
		assertThat(downstreamCaller.get()).isEqualTo(new AcpCaller("bob", null, Map.of("issuer", "https://idp.example")));
		assertThat(downstreamAnswer.get().identity()).isEqualTo(ALICE);
		assertThat(audited).extracting(AcpForwarder.Event::kind)
			.containsExactly(AcpForwarder.Kind.PROMPT, AcpForwarder.Kind.PERMISSION_ANSWER);
		assertThat(audited.get(0).identity()).isEqualTo(BOB);
		assertThat(audited.get(0).caller()).isEqualTo(AcpCaller.of(BOB));
		assertThat(audited.get(0).upstreamSessionId()).isEqualTo(upstreamSession);
		assertThat(audited.get(0).downstreamSessionId()).isEqualTo(downstreamSession);
		assertThat(audited.get(1).identity()).isEqualTo(ALICE);
	}

	private static RequestPermissionRequest permission(String sessionId) {
		return new RequestPermissionRequest(sessionId,
				new ToolCallUpdate("call-1", "Approve the payout", ToolKind.EDIT, ToolCallStatus.PENDING),
				List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE)));
	}

}
