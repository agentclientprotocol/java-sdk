/*
 * Copyright 2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.support;

import java.time.Duration;
import java.util.List;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.error.AcpTimeoutException;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An annotated agent's {@code userResponseTimeout} reaches its agent: a permission request waits
 * for it while the request timeout is shorter, and unset the permission request waits for the
 * request timeout, as before.
 */
class UserResponseTimeoutTest {

	private static final Duration SHORT = Duration.ofMillis(200);

	private static final Duration USER_DELAY = Duration.ofMillis(600);

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final String SESSION = "user-response";

	/** Asks permission once: end_turn when granted, refusal when denied, cancelled when it timed out. */
	@AcpAgent
	static class AskingAgent {

		@NewSession
		AcpSchema.NewSessionResponse newSession() {
			return new AcpSchema.NewSessionResponse(SESSION, null, null);
		}

		@Prompt
		PromptResponse prompt(SyncPromptContext context) {
			try {
				return context.askPermission("Write a file") ? PromptResponse.endTurn() : PromptResponse.refusal();
			}
			catch (AcpTimeoutException timedOut) {
				return PromptResponse.cancelled();
			}
		}

	}

	private static AcpSchema.StopReason promptWith(AcpAgentSupport.Builder builder) {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpAgentSupport agent = builder.transport(pair.agentTransport()).build();
		agent.start();
		AcpAsyncClient client = AcpClient.async(pair.clientTransport())
			.requestTimeout(TIMEOUT)
			.requestPermissionHandler(request -> Mono
				.just(new AcpSchema.RequestPermissionResponse(
						new AcpSchema.PermissionSelected(request.options().get(0).optionId())))
				.delayElement(USER_DELAY))
			.build();
		try {
			client.initialize().block(TIMEOUT);
			client.newSession(new AcpSchema.NewSessionRequest("/w", List.of())).block(TIMEOUT);
			PromptResponse response = client
				.prompt(new AcpSchema.PromptRequest(SESSION, List.of(new AcpSchema.TextContent("go"))))
				.block(TIMEOUT);
			return response.stopReason();
		}
		finally {
			client.closeGracefully().block(TIMEOUT);
			agent.close();
		}
	}

	@Test
	void thePermissionRequestOutlivesTheRequestTimeout() {
		assertThat(promptWith(AcpAgentSupport.create(new AskingAgent())
			.requestTimeout(SHORT)
			.userResponseTimeout(TIMEOUT))).isEqualTo(AcpSchema.StopReason.END_TURN);
	}

	@Test
	void unsetThePermissionRequestEndsAtTheRequestTimeout() {
		assertThat(promptWith(AcpAgentSupport.create(new AskingAgent()).requestTimeout(SHORT).userResponseTimeout(null)))
			.isEqualTo(AcpSchema.StopReason.CANCELLED);
	}

	@Test
	void aNegativeUserResponseTimeoutIsRefused() {
		AcpAgentSupport.Builder builder = AcpAgentSupport.create(new AskingAgent());
		assertThatThrownBy(() -> builder.userResponseTimeout(Duration.ofSeconds(-1)))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
