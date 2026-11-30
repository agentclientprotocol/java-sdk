/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.integration;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpAsyncAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationCapabilities;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ReadTextFileRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The rule that an agent passes the turn's caller on: the permission and elicitation requests a
 * prompt turn sends through its context carry the caller of the prompt request, unless they name
 * one themselves; machine requests (files) go as given; and the client's answer carries the
 * answerer's own caller back, which the SDK never fills from the turn's.
 */
class CallerPassOnTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	private static final AcpCaller ALICE = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

	private final InMemoryTransportPair pair = InMemoryTransportPair.create();

	private final List<RequestPermissionRequest> permissionRequests = new CopyOnWriteArrayList<>();

	private final List<CreateElicitationRequest> elicitations = new CopyOnWriteArrayList<>();

	private final List<ReadTextFileRequest> reads = new CopyOnWriteArrayList<>();

	@AfterEach
	void close() {
		pair.closeGracefully().block(TIMEOUT);
	}

	/** A client whose permission handler is Alice, a supervisor, answering with her own caller. */
	private AcpAsyncClient client() {
		AcpAsyncClient client = AcpClient.async(pair.clientTransport())
			.requestTimeout(TIMEOUT)
			.clientCapabilities(AcpSchema.ClientCapabilities.builder()
				.readTextFile()
				.elicitation(ElicitationCapabilities.formOnly())
				.build())
			.requestPermissionHandler(request -> {
				permissionRequests.add(request);
				return Mono.just(new RequestPermissionResponse(
						new PermissionSelected(request.options().get(0).optionId()), ALICE.addToMeta(null)));
			})
			.createElicitationHandler(request -> {
				elicitations.add(request);
				return Mono.just(CreateElicitationResponse.decline());
			})
			.readTextFileHandler(request -> {
				reads.add(request);
				return Mono.just(new AcpSchema.ReadTextFileResponse("content"));
			})
			.build();
		client.initialize().block(TIMEOUT);
		return client;
	}

	private AcpAsyncAgent startAgent(AcpAgent.PromptHandler prompt) {
		AcpAsyncAgent agent = AcpAgent.async(pair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> Mono.just(AcpSchema.InitializeResponse.ok()))
			.promptHandler(prompt)
			.build();
		agent.start().block(TIMEOUT);
		return agent;
	}

	private static PromptRequest prompt(AcpCaller caller) {
		return new PromptRequest("s1", List.of(new TextContent("approve the claim")), caller.addToMeta(null));
	}

	@Test
	void theTurnsCallerAndTheAnswerersCallerBothArriveIntact() {
		AtomicReference<AcpCaller> turnCaller = new AtomicReference<>();
		AtomicReference<AcpCaller> answerer = new AtomicReference<>();
		startAgent((request, context) -> {
			turnCaller.set(AcpCaller.fromMeta(request.meta()).orElse(null));
			return context.client()
				.requestPermission(permission(null))
				.doOnNext(response -> answerer.set(AcpCaller.fromMeta(response.meta()).orElse(null)))
				.thenReturn(PromptResponse.endTurn());
		});
		AcpAsyncClient client = client();

		client.prompt(prompt(BOB)).block(TIMEOUT);

		assertThat(permissionRequests).singleElement()
			.satisfies(request -> assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB));
		assertThat(turnCaller.get()).isEqualTo(BOB);
		assertThat(answerer.get()).isEqualTo(ALICE);
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void theConvenienceCallsCarryTheCallerOnTheSyncContextToo() {
		AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
			.requestTimeout(TIMEOUT)
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.promptHandler((request, context) -> {
				context.askPermission("Approve the payout", ToolKind.EDIT);
				context.askChoice("Which reserve?", "low", "high");
				return PromptResponse.endTurn();
			})
			.build();
		agent.start();
		AcpAsyncClient client = client();

		client.prompt(prompt(BOB)).block(TIMEOUT);

		assertThat(permissionRequests).hasSize(2)
			.allSatisfy(request -> assertThat(AcpCaller.fromMeta(request.meta())).contains(BOB));
		client.closeGracefully().block(TIMEOUT);
		agent.close();
	}

	@Test
	void aRequestThatNamesItsOwnCallerKeepsIt() {
		AcpCaller system = new AcpCaller("claims-bot");
		startAgent((request, context) -> context.client()
			.requestPermission(permission(system.addToMeta(Map.of("traceparent", "00-x"))))
			.thenReturn(PromptResponse.endTurn()));
		AcpAsyncClient client = client();

		client.prompt(prompt(BOB)).block(TIMEOUT);

		assertThat(permissionRequests).singleElement().satisfies(request -> {
			assertThat(AcpCaller.fromMeta(request.meta())).contains(system);
			assertThat(request.meta()).containsEntry("traceparent", "00-x");
		});
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void anElicitationCarriesTheCallerAndAFileReadDoesNot() {
		startAgent((request, context) -> context.client()
			.createElicitation(CreateElicitationRequest.form("s1", "Reserve amount?",
					new AcpSchema.ElicitationSchema(Map.of(), null)))
			.then(context.readFile("/claims/42.txt"))
			.thenReturn(PromptResponse.endTurn()));
		AcpAsyncClient client = client();

		client.prompt(prompt(BOB)).block(TIMEOUT);

		assertThat(elicitations).singleElement().satisfies(elicitation -> {
			assertThat(AcpCaller.fromMeta(elicitation.meta())).contains(BOB);
			assertThat(elicitation.message()).isEqualTo("Reserve amount?");
			assertThat(elicitation.mode()).isEqualTo(CreateElicitationRequest.MODE_FORM);
			assertThat(elicitation.requestedSchema()).isNotNull();
		});
		assertThat(reads).singleElement().satisfies(read -> assertThat(read.meta()).isNull());
		client.closeGracefully().block(TIMEOUT);
	}

	@Test
	void aTurnWithoutACallerAddsNoMeta() {
		startAgent((request, context) -> context.client()
			.requestPermission(permission(null))
			.then(context.client()
				.createElicitation(CreateElicitationRequest.form("s1", "Why?",
						new AcpSchema.ElicitationSchema(Map.of(), null))))
			.thenReturn(PromptResponse.endTurn()));
		AcpAsyncClient client = client();

		client.prompt(new PromptRequest("s1", List.of(new TextContent("hi")))).block(TIMEOUT);

		assertThat(permissionRequests).singleElement().satisfies(request -> assertThat(request.meta()).isNull());
		assertThat(elicitations).singleElement().satisfies(request -> assertThat(request.meta()).isNull());
		client.closeGracefully().block(TIMEOUT);
	}

	private static RequestPermissionRequest permission(Map<String, Object> meta) {
		return new RequestPermissionRequest("s1", new ToolCallUpdate("t1", "Approve the payout", ToolKind.EDIT,
				ToolCallStatus.PENDING), List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE)),
				meta);
	}

}
