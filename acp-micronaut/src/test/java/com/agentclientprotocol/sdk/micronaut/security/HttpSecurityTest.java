/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.net.Authenticator;
import java.net.PasswordAuthentication;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Over HTTP on Micronaut's own server with micronaut-security: the {@code Authentication} of each
 * request reaches the handler, with its roles and issuer, as a parameter and through the
 * application's {@code SecurityService}.
 */
class HttpSecurityTest {

	@Test
	void theRequestsAuthenticationReachesTheHandler() {
		try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class,
				Map.of(SecurityTestBeans.AGENT, "true", SecurityTestBeans.ACCOUNTS, "true", "acp.agent.transport.type",
						"http", "micronaut.server.port", "-1", "micronaut.security.intercept-url-map[0].pattern", "/acp",
						"micronaut.security.intercept-url-map[0].access[0]", "isAuthenticated()"))) {
			SecurityTestBeans.IdentityAgent agent = server.getApplicationContext()
				.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = AcpClient
				.sync(new StreamableHttpAcpClientTransport(URI.create("http://localhost:" + server.getPort() + "/acp"),
						AcpJsonMapper.createDefault(), signedIn("bob")))
				.requestTimeout(Duration.ofSeconds(10))
				.build();
			try {
				client.initialize();
				String session = client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
				client.prompt(new AcpSchema.PromptRequest(session, List.of(new AcpSchema.TextContent("look"))));
			}
			finally {
				client.closeGracefully();
			}

			assertThat(agent.seen).containsExactly("new:bob", "prompt:bob/true/bob/true/[ADJUSTER]/https://desk");
		}
	}

	private static HttpClient signedIn(String user) {
		return HttpClient.newBuilder().authenticator(new Authenticator() {
			@Override
			protected PasswordAuthentication getPasswordAuthentication() {
				return new PasswordAuthentication(user, "secret".toCharArray());
			}
		}).build();
	}

}
