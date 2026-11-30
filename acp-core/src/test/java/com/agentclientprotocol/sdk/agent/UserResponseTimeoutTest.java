/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.error.AcpTimeoutException;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationCapabilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The requests that wait for the user ({@code session/request_permission},
 * {@code elicitation/create}) wait for the builder's {@code userResponseTimeout}, while the
 * requests a machine answers still end at its {@code requestTimeout}. Unset, both wait for the
 * request timeout, as before the setting existed.
 */
class UserResponseTimeoutTest {

	/** The machine request timeout in these tests; the user answers after three times as long. */
	private static final Duration SHORT = Duration.ofMillis(200);

	private static final Duration USER_DELAY = Duration.ofMillis(600);

	private static final Duration LONG = Duration.ofSeconds(10);

	private final InMemoryTransportPair pair = InMemoryTransportPair.create();

	private AcpAsyncClient client;

	private AcpAsyncAgent agent;

	@AfterEach
	void close() {
		if (client != null) {
			client.closeGracefully().block(LONG);
		}
		if (agent != null) {
			agent.closeGracefully().block(LONG);
		}
		pair.closeGracefully().block(LONG);
	}

	private static AcpSchema.RequestPermissionRequest permission() {
		return new AcpSchema.RequestPermissionRequest("s1",
				new AcpSchema.ToolCallUpdate("call-1", "Write a file", AcpSchema.ToolKind.EDIT,
						AcpSchema.ToolCallStatus.PENDING),
				List.of(new AcpSchema.PermissionOption("allow", "Allow", AcpSchema.PermissionOptionKind.ALLOW_ONCE)));
	}

	private static CreateElicitationRequest elicitation() {
		return CreateElicitationRequest.url("s1", "Authorize access", "e1", "https://agent.example.com/connect");
	}

	/** A client whose user answers each permission and elicitation after {@code userDelay}. */
	private void connectClient(Duration userDelay) {
		client = AcpClient.async(pair.clientTransport())
			.requestTimeout(LONG)
			.clientCapabilities(AcpSchema.ClientCapabilities.builder()
				.fs(new AcpSchema.FileSystemCapability(true, false))
				.elicitation(ElicitationCapabilities.urlOnly())
				.build())
			.requestPermissionHandler(request -> Mono
				.just(new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionSelected("allow")))
				.delayElement(userDelay))
			.createElicitationHandler(request -> Mono.just(CreateElicitationResponse.accept()).delayElement(userDelay))
			.readTextFileHandler(request -> Mono.never())
			.build();
		client.initialize().block(LONG);
	}

	private AcpAgent.AsyncAgentBuilder agentBuilder() {
		return AcpAgent.async(pair.agentTransport())
			.promptHandler((request, context) -> Mono.just(AcpSchema.PromptResponse.endTurn()));
	}

	private void start(AcpAgent.AsyncAgentBuilder builder) {
		agent = builder.build();
		agent.start().block(LONG);
	}

	@Test
	void aUserMayAnswerAfterTheRequestTimeoutWhenTheUserResponseTimeoutIsLonger() {
		start(agentBuilder().requestTimeout(SHORT).userResponseTimeout(LONG));
		connectClient(USER_DELAY);

		AcpSchema.RequestPermissionResponse permission = agent.requestPermission(permission()).block(LONG);
		assertThat(permission).isNotNull();
		assertThat(permission.outcome()).isEqualTo(new AcpSchema.PermissionSelected("allow"));
		CreateElicitationResponse elicited = agent.createElicitation(elicitation()).block(LONG);
		assertThat(elicited).isNotNull();
		assertThat(elicited.action()).isEqualTo(AcpSchema.ElicitationAction.ACCEPT);
	}

	@Test
	void aMachineRequestStillEndsAtTheRequestTimeout() {
		start(agentBuilder().requestTimeout(SHORT).userResponseTimeout(LONG));
		connectClient(USER_DELAY);

		long started = System.nanoTime();
		Throwable failure = catchThrowable(
				() -> agent.readTextFile(new AcpSchema.ReadTextFileRequest("s1", "/f", null, null)).block(LONG));
		assertThat(failure).hasCauseInstanceOf(TimeoutException.class);
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LONG);
	}

	@Test
	void unsetTheUserWaitsForTheRequestTimeoutAsBefore() {
		start(agentBuilder().requestTimeout(SHORT));
		connectClient(USER_DELAY);

		assertThat(catchThrowable(() -> agent.requestPermission(permission()).block(LONG)))
			.hasCauseInstanceOf(TimeoutException.class);
		assertThat(catchThrowable(() -> agent.createElicitation(elicitation()).block(LONG)))
			.hasCauseInstanceOf(TimeoutException.class);
	}

	@Test
	void aUserWhoTakesLongerThanTheUserResponseTimeoutFailsTheCall() {
		start(agentBuilder().requestTimeout(LONG).userResponseTimeout(SHORT));
		connectClient(LONG.multipliedBy(2));

		long started = System.nanoTime();
		assertThat(catchThrowable(() -> agent.requestPermission(permission()).block(LONG)))
			.hasCauseInstanceOf(TimeoutException.class);
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LONG);
	}

	@Test
	void zeroWaitsForTheUserWithoutALimit() {
		start(agentBuilder().requestTimeout(SHORT).userResponseTimeout(Duration.ZERO));
		connectClient(USER_DELAY);

		AcpSchema.RequestPermissionResponse permission = agent.requestPermission(permission()).block(LONG);
		assertThat(permission).isNotNull();
	}

	@Test
	void theBuilderRefusesANullOrNegativeUserResponseTimeout() {
		AcpAgent.AsyncAgentBuilder builder = agentBuilder();
		assertThatThrownBy(() -> builder.userResponseTimeout(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> builder.userResponseTimeout(Duration.ofSeconds(-1)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theSyncBuilderPassesTheUserResponseTimeoutOn() {
		AcpSyncAgent sync = AcpAgent.sync(pair.agentTransport())
			.requestTimeout(SHORT)
			.userResponseTimeout(LONG)
			.promptHandler((request, context) -> AcpSchema.PromptResponse.endTurn())
			.build();
		agent = sync.async();
		sync.start();
		connectClient(USER_DELAY);

		assertThat(sync.requestPermission(permission()).outcome())
			.isEqualTo(new AcpSchema.PermissionSelected("allow"));
		assertThat(sync.createElicitation(elicitation()).action()).isEqualTo(AcpSchema.ElicitationAction.ACCEPT);
		assertThatThrownBy(() -> sync.readTextFile(new AcpSchema.ReadTextFileRequest("s1", "/f", null, null)))
			.isInstanceOf(AcpTimeoutException.class);
	}

	@Test
	void theSyncFacadeDoesNotCutAUserShortOnceTheUserResponseTimeoutIsSet() {
		// The facade's own block timeout (5 minutes from the builder) stands in as SHORT here.
		start(agentBuilder().requestTimeout(SHORT).userResponseTimeout(LONG));
		connectClient(USER_DELAY);

		AcpSyncAgent unbounded = new AcpSyncAgent(agent, SHORT, null);
		assertThat(unbounded.requestPermission(permission()).outcome())
			.isEqualTo(new AcpSchema.PermissionSelected("allow"));
		AcpSyncAgent bounded = new AcpSyncAgent(agent, SHORT);
		assertThatThrownBy(() -> bounded.requestPermission(permission())).isInstanceOf(AcpTimeoutException.class);
	}

	@Test
	void theSyncBuilderLiftsTheFacadesBlockTimeoutOnlyWhenTheUserResponseTimeoutIsSet() {
		AcpAsyncAgent unused = agentBuilder().build();
		assertThat(new AcpSyncAgent(unused, true).userResponseBlockTimeout()).isNull();
		assertThat(new AcpSyncAgent(unused, false).userResponseBlockTimeout()).isEqualTo(Duration.ofMinutes(5));
	}

}
