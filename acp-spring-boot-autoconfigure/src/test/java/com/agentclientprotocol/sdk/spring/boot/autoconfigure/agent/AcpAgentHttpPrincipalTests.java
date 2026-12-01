/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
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
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The user Spring Security authenticated for each request reaches an {@code @AcpAgent} handler
 * method through the servlet host, per request: as its {@link Principal} and {@code Authentication}
 * parameters, its {@code AcpIdentity} with the request's authorities, and in the
 * {@code SecurityContextHolder} while the handler runs. The connection is bound to the user of its
 * {@code initialize}, and a later request on it from another user is refused with 403 before the
 * agent sees it.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=http" })
class AcpAgentHttpPrincipalTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	@LocalServerPort
	private int port;

	@Autowired
	private PrincipalAgent agent;

	private URI endpoint;

	@BeforeEach
	void endpoint() {
		this.endpoint = URI.create("http://127.0.0.1:" + this.port + "/acp");
		this.agent.sessions.clear();
	}

	@Test
	void theAuthenticatedUserReachesTheHandlerAndAnotherUserIsRefused() throws Exception {
		HttpResponse<String> initialized = HttpProbes.initialize(this.endpoint, null, basic("alice"));
		assertThat(initialized.statusCode()).isEqualTo(200);
		String connection = initialized.headers().firstValue("Acp-Connection-Id").orElseThrow();

		assertThat(newSession(connection, "bob", "/bob")).isEqualTo(403);
		assertThat(newSession(connection, null, "/anonymous")).isEqualTo(401);
		assertThat(newSession(connection, "alice", "/alice")).isEqualTo(202);

		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (this.agent.sessions.isEmpty() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(this.agent.sessions).containsExactly("/alice by alice/alice/alice/[ROLE_USER, FACTOR_PASSWORD]");
	}

	private int newSession(String connection, String user, String cwd) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(this.endpoint)
			.timeout(TIMEOUT)
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Acp-Connection-Id", connection)
			.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":\"" + cwd
					+ "\",\"method\":\"session/new\",\"params\":{\"cwd\":\"" + cwd + "\",\"mcpServers\":[]}}"));
		if (user != null) {
			basic(user).forEach(request::header);
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	private static Map<String, String> basic(String user) {
		return Map.of("Authorization",
				"Basic " + Base64.getEncoder().encodeToString((user + ":secret").getBytes(StandardCharsets.UTF_8)));
	}

	@AcpAgent(name = "principal-agent", version = "1.0")
	static class PrincipalAgent {

		final List<String> sessions = new CopyOnWriteArrayList<>();

		@NewSession
		public NewSessionResponse newSession(NewSessionRequest request, Principal principal,
				Authentication authentication, AcpIdentity identity) {
			Authentication held = SecurityContextHolder.getContext().getAuthentication();
			this.sessions.add(request.cwd() + " by " + principal.getName() + "/" + authentication.getName() + "/"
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
		PrincipalAgent principalAgent() {
			return new PrincipalAgent();
		}

		@Bean
		SecurityFilterChain acpSecurity(HttpSecurity http) throws Exception {
			return http.authorizeHttpRequests(requests -> requests.requestMatchers("/acp").authenticated())
				.httpBasic(Customizer.withDefaults())
				.csrf(csrf -> csrf.ignoringRequestMatchers("/acp"))
				.build();
		}

		@Bean
		UserDetailsService users() {
			return new InMemoryUserDetailsManager(
					User.withUsername("alice").password("{noop}secret").roles("USER").build(),
					User.withUsername("bob").password("{noop}secret").roles("USER").build());
		}

	}

}
