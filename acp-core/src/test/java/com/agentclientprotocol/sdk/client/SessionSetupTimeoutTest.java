/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import com.agentclientprotocol.sdk.MockAcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The requests that set up a session wait the client's {@code sessionSetupTimeout} when it is set,
 * and the request timeout otherwise; every other request keeps the request timeout. An agent that
 * starts a CLI for each session (through {@code npx}, the first time a download) can take longer
 * to answer {@code session/new} than the request timeout allows.
 */
class SessionSetupTimeoutTest {

	private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(200);

	private static final Duration SLOW = Duration.ofMillis(800);

	private static final Duration WAIT = Duration.ofSeconds(10);

	private static final Set<String> SLOW_METHODS = Set.of(AcpSchema.METHOD_SESSION_NEW, AcpSchema.METHOD_SESSION_LOAD,
			AcpSchema.METHOD_SESSION_SET_MODE);

	/** Answers initialize at once, and session/new, session/load and session/set_mode after {@link #SLOW}. */
	private static MockAcpClientTransport slowSessionAgent() {
		return new MockAcpClientTransport((t, msg) -> {
			if (!(msg instanceof AcpSchema.JSONRPCRequest request)) {
				return;
			}
			if (AcpSchema.METHOD_INITIALIZE.equals(request.method())) {
				t.simulateIncomingMessage(new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, request.id(),
						AcpSchema.InitializeResponse.ok(new AcpSchema.AgentCapabilities(true, null, null)), null));
			}
			else if (SLOW_METHODS.contains(request.method())) {
				Object result = switch (request.method()) {
					case AcpSchema.METHOD_SESSION_NEW -> new AcpSchema.NewSessionResponse("s1");
					case AcpSchema.METHOD_SESSION_LOAD -> new AcpSchema.LoadSessionResponse(null);
					default -> new AcpSchema.SetSessionModeResponse();
				};
				Mono.delay(SLOW, Schedulers.parallel()).subscribe(tick -> {
					try {
						t.simulateIncomingMessage(
								new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, request.id(), result, null));
					}
					catch (RuntimeException closed) {
						// the client was closed first
					}
				});
			}
		});
	}

	private static AcpSchema.NewSessionRequest newSession() {
		return new AcpSchema.NewSessionRequest("/w", List.of());
	}

	@Test
	void withoutItSessionNewWaitsTheRequestTimeout() {
		AcpAsyncClient client = AcpClient.async(slowSessionAgent()).requestTimeout(REQUEST_TIMEOUT).build();
		try {
			client.initialize().block(WAIT);
			assertThatThrownBy(() -> client.newSession(newSession()).block(WAIT))
				.hasCauseInstanceOf(TimeoutException.class);
		}
		finally {
			client.close();
		}
	}

	@Test
	void sessionNewAndLoadWaitTheSessionSetupTimeoutAndOtherRequestsTheRequestTimeout() {
		AcpAsyncClient client = AcpClient.async(slowSessionAgent())
			.requestTimeout(REQUEST_TIMEOUT)
			.sessionSetupTimeout(WAIT)
			.build();
		try {
			client.initialize().block(WAIT);

			assertThat(client.newSession(newSession()).block(WAIT).sessionId()).isEqualTo("s1");
			assertThat(client.loadSession(new AcpSchema.LoadSessionRequest("s1", "/w", List.of())).block(WAIT))
				.isNotNull();
			assertThatThrownBy(() -> client.setSessionMode(new AcpSchema.SetSessionModeRequest("s1", "code"))
				.block(WAIT)).hasCauseInstanceOf(TimeoutException.class);
		}
		finally {
			client.close();
		}
	}

	@Test
	void aSyncClientTakesItToo() {
		AcpSyncClient client = AcpClient.sync(slowSessionAgent())
			.requestTimeout(REQUEST_TIMEOUT)
			.sessionSetupTimeout(WAIT)
			.build();
		try {
			client.initialize();
			assertThat(client.newSession(newSession()).sessionId()).isEqualTo("s1");
		}
		finally {
			client.close();
		}
	}

	@Test
	void zeroMeansNoLimit() {
		AcpAsyncClient client = AcpClient.async(slowSessionAgent())
			.requestTimeout(REQUEST_TIMEOUT)
			.sessionSetupTimeout(Duration.ZERO)
			.build();
		try {
			client.initialize().block(WAIT);
			assertThat(client.newSession(newSession()).block(WAIT).sessionId()).isEqualTo("s1");
		}
		finally {
			client.close();
		}
	}

	@Test
	void aShorterSessionSetupTimeoutBoundsSessionNew() {
		AcpAsyncClient client = AcpClient.async(slowSessionAgent())
			.requestTimeout(WAIT)
			.sessionSetupTimeout(REQUEST_TIMEOUT)
			.build();
		try {
			client.initialize().block(WAIT);
			assertThatThrownBy(() -> client.newSession(newSession()).block(WAIT))
				.hasCauseInstanceOf(TimeoutException.class);
		}
		finally {
			client.close();
		}
	}

	@Test
	void sessionSetupTimeoutRejectsNullAndNegative() {
		MockAcpClientTransport transport = new MockAcpClientTransport();
		assertThatThrownBy(() -> AcpClient.async(transport).sessionSetupTimeout(null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> AcpClient.sync(transport).sessionSetupTimeout(Duration.ofSeconds(-1)))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
