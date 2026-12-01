/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.test.http.HttpProbes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.MapReactiveUserDetailsService;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.util.matcher.NegatedServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * In a reactive application the user Spring Security authenticated for each request reaches the
 * {@code @AcpAgent}'s handler through the WebFlux host: as an {@code Authentication} parameter, its
 * {@code AcpIdentity} with the request's authorities, and in the {@code SecurityContextHolder} of
 * the handler's thread. The connection is bound to the user of its {@code initialize}: another
 * user's request on it is refused with 403.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "spring.autoconfigure.exclude=",
		"spring.main.web-application-type=reactive", "spring.acp.agent.transport.type=http" })
class AcpAgentReactiveIdentityTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	@LocalServerPort
	private int port;

	@Autowired
	private IdentityAgent agent;

	private URI endpoint = URI.create("http://127.0.0.1/acp");

	@BeforeEach
	void endpoint() {
		this.endpoint = URI.create("http://127.0.0.1:" + this.port + "/acp");
		this.agent.sessions.clear();
	}

	@Test
	void eachRequestsUserReachesTheHandlerAndAnotherUserIsRefused() throws Exception {
		HttpResponse<String> initialized = HttpProbes.initialize(this.endpoint, null, basic("alice"));
		assertThat(initialized.statusCode()).isEqualTo(200);
		String connection = initialized.headers().firstValue("Acp-Connection-Id").orElseThrow();

		assertThat(newSession(connection, "bob", "/bob")).isEqualTo(403);
		assertThat(newSession(connection, "alice", "/alice")).isEqualTo(202);

		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (this.agent.sessions.isEmpty() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(this.agent.sessions).containsExactly("/alice by alice/alice/[ROLE_SUPERVISOR]");
	}

	private int newSession(String connection, String user, String cwd) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(this.endpoint)
			.timeout(TIMEOUT)
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Acp-Connection-Id", connection)
			.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":\"" + cwd
					+ "\",\"method\":\"session/new\",\"params\":{\"cwd\":\"" + cwd + "\",\"mcpServers\":[]}}"));
		basic(user).forEach(request::header);
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	private static Map<String, String> basic(String user) {
		return Map.of("Authorization",
				"Basic " + Base64.getEncoder().encodeToString((user + ":secret").getBytes(StandardCharsets.UTF_8)));
	}

	@AcpAgent(name = "identity-agent", version = "1.0")
	static class IdentityAgent {

		final List<String> sessions = new CopyOnWriteArrayList<>();

		@NewSession
		public NewSessionResponse newSession(NewSessionRequest request, Authentication authentication,
				AcpIdentity identity) {
			Authentication held = SecurityContextHolder.getContext().getAuthentication();
			this.sessions.add(request.cwd() + " by " + authentication.getName() + "/"
					+ (held != null ? held.getName() : "-") + "/" + identity.authorities());
			return new NewSessionResponse("s" + request.cwd(), null, null);
		}

		@Prompt
		public PromptResponse prompt() {
			return PromptResponse.endTurn();
		}

	}

	@SpringBootConfiguration
	@EnableAutoConfiguration(exclude = AcpAgentScanAutoConfiguration.class)
	static class SecuredApplication {

		@Bean
		IdentityAgent identityAgent() {
			return new IdentityAgent();
		}

		@Bean
		SecurityWebFilterChain acpSecurity(ServerHttpSecurity http) {
			return http.authorizeExchange(exchanges -> exchanges.pathMatchers("/acp").authenticated().anyExchange().permitAll())
				.httpBasic(Customizer.withDefaults())
				.csrf(csrf -> csrf.requireCsrfProtectionMatcher(
						new NegatedServerWebExchangeMatcher(ServerWebExchangeMatchers.pathMatchers("/acp"))))
				.build();
		}

		@Bean
		MapReactiveUserDetailsService users() {
			return new MapReactiveUserDetailsService(
					User.withUsername("alice").password("{noop}secret").roles("SUPERVISOR").build(),
					User.withUsername("bob").password("{noop}secret").roles("ADJUSTER").build());
		}

	}

}
