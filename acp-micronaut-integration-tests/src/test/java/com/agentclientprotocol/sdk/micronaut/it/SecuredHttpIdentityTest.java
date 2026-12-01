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
import java.time.Duration;
import java.util.List;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.client.transport.WebSocketAcpClientTransport;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.annotation.Property;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The secured HTTP host of {@link SecuredHttpAcceptanceTest}, with the {@link DeskAgent} in place
 * of the {@code ClaimsAgent}: the {@code Authentication} micronaut-security put on each request
 * reaches the handlers, with its roles and issuer, as their parameter and through the application's
 * {@code SecurityService}, over Streamable HTTP and WebSocket. Each POST delivers its own
 * authentication; a connection is bound to the issuer and subject of the request that opened it, so
 * another user, or the same name from another issuer, is refused with 403.
 */
@MicronautTest(environments = "secured")
@Property(name = DeskAgent.ENABLED, value = "true")
class SecuredHttpIdentityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	@Inject
	EmbeddedServer server;

	@Inject
	DeskAgent agent;

	@BeforeEach
	void clear() {
		agent.seen.clear();
		agent.logins.clear();
	}

	@Test
	void theRequestsAuthenticationReachesTheHandlerOverStreamableHttp() {
		prompt(new StreamableHttpAcpClientTransport(uri("http"), AcpJsonMapper.createDefault(),
				signedIn("bob", "secret")));

		assertThat(agent.seen).containsExactly("new:bob/[ADJUSTER]/" + Accounts.DESK, "prompt:bob/bob/bob/bob/true");
	}

	@Test
	void theHandshakesAuthenticationReachesTheHandlerOverWebSocket() {
		prompt(new WebSocketAcpClientTransport(uri("ws"), AcpJsonMapper.createDefault(),
				signedIn(Accounts.USER, Accounts.PASSWORD)));

		assertThat(agent.seen).containsExactly("new:alice/[SUPERVISOR]/" + Accounts.DESK,
				"prompt:alice/alice/alice/alice/false");
	}

	@Test
	void eachPostDeliversItsOwnAuthenticationAndTheConnectionIsBoundToIssuerAndSubject() throws Exception {
		HttpResponse<String> initialized = post(null, Accounts.USER, Accounts.PASSWORD,
				"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}");
		assertThat(initialized.statusCode()).isEqualTo(200);
		String connection = initialized.headers().firstValue("Acp-Connection-Id").orElseThrow();

		assertThat(newSession(connection, Accounts.USER, Accounts.PASSWORD, "/first")).isEqualTo(202);
		assertThat(newSession(connection, Accounts.USER, Accounts.PASSWORD, "/second")).isEqualTo(202);
		// Another user, and alice of another issuer, on alice's connection.
		assertThat(newSession(connection, "bob", "secret", "/bob")).isEqualTo(403);
		assertThat(newSession(connection, Accounts.USER, Accounts.OTHER_PASSWORD, "/other")).isEqualTo(403);
		assertThat(newSession(connection, null, null, "/anonymous")).isEqualTo(401);

		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (agent.seen.size() < 2 && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		Thread.sleep(200);
		assertThat(agent.seen).containsExactly("new:alice/[SUPERVISOR]/" + Accounts.DESK,
				"new:alice/[SUPERVISOR]/" + Accounts.DESK);
		// Two requests, two authentications: the second session saw the second request's.
		assertThat(agent.logins).hasSize(2).doesNotHaveDuplicates();
	}

	private int newSession(String connection, @Nullable String user, @Nullable String password, String cwd)
			throws Exception {
		return post(connection, user, password, "{\"jsonrpc\":\"2.0\",\"id\":\"" + cwd
				+ "\",\"method\":\"session/new\",\"params\":{\"cwd\":\"" + cwd + "\",\"mcpServers\":[]}}")
			.statusCode();
	}

	private HttpResponse<String> post(@Nullable String connection, @Nullable String user, @Nullable String password,
			String json) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri("http"))
			.timeout(TIMEOUT)
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString(json));
		if (connection != null) {
			request.header("Acp-Connection-Id", connection);
		}
		if (user != null && password != null) {
			request.header("Authorization", DeskBrowser.basic(user, password));
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	/** A session and a prompt the agent records, over {@code transport}. */
	private static void prompt(AcpClientTransport transport) {
		AcpSyncClient client = AcpClient.sync(transport).requestTimeout(TIMEOUT).build();
		try {
			client.initialize();
			String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
			client.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("look"))));
		}
		finally {
			client.closeGracefully();
		}
	}

	private URI uri(String scheme) {
		return URI.create(scheme + "://localhost:" + server.getPort() + "/acp");
	}

	private static HttpClient signedIn(String user, String password) {
		return HttpClient.newBuilder().authenticator(new Authenticator() {
			@Override
			protected PasswordAuthentication getPasswordAuthentication() {
				return new PasswordAuthentication(user, password.toCharArray());
			}
		}).build();
	}

}
