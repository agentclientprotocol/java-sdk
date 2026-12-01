/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.net.Authenticator;
import java.net.PasswordAuthentication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.client.transport.WebSocketAcpClientTransport;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The application's {@link ClaimsAgent} served over Streamable HTTP and WebSocket on Micronaut's
 * own HTTP server, with {@code micronaut-security} protecting {@code /acp} like any other route
 * ({@code application-secured.properties}): alice, signed in with HTTP basic authentication, reaches
 * the agent's handlers, which receive her as their {@code Principal}; an anonymous client is
 * refused with 401 before the ACP endpoint sees the request.
 */
@MicronautTest(environments = "secured")
class SecuredHttpAcceptanceTest {

	@Inject
	EmbeddedServer server;

	@BeforeEach
	void resetPrompts() {
		ClaimsAgent.PROMPTED_BY.clear();
	}

	@Test
	void aliceReachesTheAgentOverStreamableHttp() {
		AcpClientTransport transport = new StreamableHttpAcpClientTransport(uri("http"), AcpJsonMapper.createDefault(),
				alice());
		assertThat(prompt(transport)).isEqualTo(AcpSchema.StopReason.END_TURN);
		assertThat(ClaimsAgent.PROMPTED_BY).containsExactly(Accounts.USER);
	}

	@Test
	void aliceReachesTheAgentOverWebSocket() {
		AcpClientTransport transport = new WebSocketAcpClientTransport(uri("ws"), AcpJsonMapper.createDefault(),
				alice());
		assertThat(prompt(transport)).isEqualTo(AcpSchema.StopReason.END_TURN);
		assertThat(ClaimsAgent.PROMPTED_BY).containsExactly(Accounts.USER);
	}

	@Test
	void anAnonymousClientIsRefusedWith401() throws Exception {
		HttpClient anonymous = HttpClient.newHttpClient();
		HttpResponse<String> initialize = anonymous.send(HttpRequest.newBuilder(uri("http"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers
				.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}"))
			.build(), HttpResponse.BodyHandlers.ofString());
		assertThat(initialize.statusCode()).isEqualTo(401);
		assertThat(initialize.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
				challenge -> assertThat(challenge).startsWith("Basic"));

		HttpResponse<String> stream = anonymous.send(
				HttpRequest.newBuilder(uri("http")).header("Accept", "text/event-stream").build(),
				HttpResponse.BodyHandlers.ofString());
		assertThat(stream.statusCode()).isEqualTo(401);

		CompletableFuture<WebSocket> socket = anonymous.newWebSocketBuilder()
			.buildAsync(uri("ws"), new WebSocket.Listener() {
			});
		assertThatThrownBy(() -> socket.get(5, TimeUnit.SECONDS)).cause()
			.isInstanceOfSatisfying(WebSocketHandshakeException.class,
					refused -> assertThat(refused.getResponse().statusCode()).isEqualTo(401));
		assertThat(ClaimsAgent.PROMPTED_BY).isEmpty();
	}

	/** A session, a prompt that asks permission (granted), and the prompt's stop reason. */
	private static AcpSchema.StopReason prompt(AcpClientTransport transport) {
		List<String> updates = new CopyOnWriteArrayList<>();
		AcpSyncClient client = AcpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).sessionUpdateHandler(
				notification -> updates.add(notification.update().getClass().getSimpleName()))
			.requestPermissionHandler(request -> new AcpSchema.RequestPermissionResponse(
					new AcpSchema.PermissionSelected(request.options().get(0).optionId())))
			.build();
		try {
			client.initialize();
			String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
			return client
				.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("review"))))
				.stopReason();
		}
		finally {
			client.closeGracefully();
		}
	}

	private URI uri(String scheme) {
		return URI.create(scheme + "://localhost:" + server.getPort() + "/acp");
	}

	/** A client signing in as alice when the server asks (HTTP basic authentication). */
	private static HttpClient alice() {
		return HttpClient.newBuilder().authenticator(new Authenticator() {
			@Override
			protected PasswordAuthentication getPasswordAuthentication() {
				return new PasswordAuthentication(Accounts.USER, Accounts.PASSWORD.toCharArray());
			}
		}).build();
	}

}
