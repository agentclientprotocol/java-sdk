/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Principal;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.test.http.HttpProbes;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.test.QuarkusUnitTest;
import io.quarkus.test.common.http.TestHTTPResource;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Over HTTP, on the Vert.x route: the {@code SecurityIdentity} Quarkus authenticated for each
 * request reaches the handler of its message, roles and all, and the handler's own request context
 * holds it; a connection is bound to the user who opened it; an anonymous request on the secured
 * path gets 401.
 */
class HttpIdentityTest {

	@RegisterExtension
	static final QuarkusUnitTest app = Desk.withUsers(new QuarkusUnitTest()
		.withApplicationRoot(jar -> jar.addClasses(Desk.class, IdentityAgent.class))
		.overrideConfigKey("quarkus.acp.agent.transport.type", "http")
		.overrideConfigKey("quarkus.http.auth.permission.acp.paths", "/acp")
		.overrideConfigKey("quarkus.http.auth.permission.acp.policy", "authenticated"));

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Desk.TIMEOUT).build();

	@TestHTTPResource("/acp")
	URI endpoint;

	@Inject
	IdentityAgent agent;

	@Test
	void theRequestsUserReachesTheHandlerAndAnotherUserIsRefused() throws Exception {
		HttpResponse<String> initialized = HttpProbes.initialize(endpoint, null, Desk.basic("alice"));
		assertThat(initialized.statusCode()).isEqualTo(200);
		String connection = initialized.headers().firstValue("Acp-Connection-Id").orElseThrow();

		assertThat(newSession(connection, "bob", "/bob")).isEqualTo(403);
		assertThat(newSession(connection, null, "/anonymous")).isEqualTo(401);
		assertThat(newSession(connection, "alice", "/alice")).isEqualTo(202);

		long deadline = System.nanoTime() + Desk.TIMEOUT.toNanos();
		while (agent.sessions.isEmpty() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(agent.sessions).containsExactly("/alice by alice/alice/alice/[supervisor]");
	}

	private int newSession(String connection, String user, String cwd) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
			.timeout(Desk.TIMEOUT)
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Acp-Connection-Id", connection)
			.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":\"" + cwd
					+ "\",\"method\":\"session/new\",\"params\":{\"cwd\":\"" + cwd + "\",\"mcpServers\":[]}}"));
		if (user != null) {
			Desk.basic(user).forEach(request::header);
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	@AcpAgent(name = "identity-agent", version = "1.0")
	public static class IdentityAgent {

		final List<String> sessions = new CopyOnWriteArrayList<>();

		@Inject
		SecurityIdentity current;

		@NewSession
		public NewSessionResponse newSession(NewSessionRequest request, Principal principal, SecurityIdentity identity,
				AcpIdentity acpIdentity) {
			sessions.add(request.cwd() + " by " + principal.getName() + "/" + identity.getPrincipal().getName() + "/"
					+ current.getPrincipal().getName() + "/" + acpIdentity.authorities());
			return new NewSessionResponse("s" + request.cwd(), null, null);
		}

		@Prompt
		public PromptResponse prompt() {
			return PromptResponse.endTurn();
		}

	}

}
