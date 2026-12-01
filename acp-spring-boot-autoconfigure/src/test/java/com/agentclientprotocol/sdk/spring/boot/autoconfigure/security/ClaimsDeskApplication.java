/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Cancel;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.integration.AcpPermissionHandler;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent.AcpAgentScanAutoConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The claims desk, in miniature: a browser's REST requests, authenticated by Spring Security, go
 * through the application's one in-process client to an {@code @AcpAgent}. Adjusters (bob, carol)
 * prompt; a supervisor (alice) answers the permission requests of their turns on her own request;
 * dave is signed in but no adjuster. With {@code desk.members=true} every adjuster may work on every
 * claim; by default a claim is its creator's.
 */
@SpringBootConfiguration
@EnableAutoConfiguration(exclude = AcpAgentScanAutoConfiguration.class)
@EnableMethodSecurity
class ClaimsDeskApplication {

	@Bean
	DeskAgent deskAgent() {
		return new DeskAgent();
	}

	@Bean
	Supervisor supervisor() {
		return new Supervisor();
	}

	/** The agent's handler threads: four, so a test can look at every one after the calls. */
	@Bean(destroyMethod = "shutdownNow")
	ExecutorService deskHandlers() {
		return Executors.newFixedThreadPool(4);
	}

	@Bean
	@ConditionalOnProperty(name = "desk.members", havingValue = "true")
	AcpSessionAccess adjustersShareClaims() {
		return (sessionId, method, owner, identity) -> owner == null || owner.equals(identity)
				|| (identity != null && identity.hasAuthority("ROLE_ADJUSTER"));
	}

	@Bean
	SecurityFilterChain deskSecurity(HttpSecurity http) throws Exception {
		return http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
			.httpBasic(Customizer.withDefaults())
			.csrf(csrf -> csrf.disable())
			.build();
	}

	@Bean
	UserDetailsService users() {
		return new InMemoryUserDetailsManager(
				User.withUsername("bob").password("{noop}secret").roles("ADJUSTER").build(),
				User.withUsername("carol").password("{noop}secret").roles("ADJUSTER").build(),
				User.withUsername("alice").password("{noop}secret").roles("SUPERVISOR").build(),
				User.withUsername("dave").password("{noop}secret").roles("CLERK").build());
	}

	/** The agent: every prompt is an adjuster's, by method security. */
	@AcpAgent(name = "claims-desk", version = "1.0")
	public static class DeskAgent {

		/** What each handler call saw, in order. */
		final List<String> seen = new CopyOnWriteArrayList<>();

		/** Who each prompt's text named and who the handler saw, when they differ. */
		final List<String> mismatches = new CopyOnWriteArrayList<>();

		/**
		 * What each handler call saw; a method, since the bean is a method-security proxy whose own
		 * fields are empty.
		 * @return the record
		 */
		public List<String> seen() {
			return seen;
		}

		/**
		 * The prompts that saw another user than their text named.
		 * @return the record
		 */
		public List<String> mismatches() {
			return mismatches;
		}

		@NewSession
		public NewSessionResponse newSession(Authentication authentication) {
			seen.add("new:" + authentication.getName());
			return new NewSessionResponse("claim-" + UUID.randomUUID(), null, null);
		}

		@Cancel
		public void cancel(AcpSchema.CancelNotification notification, Authentication authentication) {
			seen.add("cancel:" + authentication.getName());
		}

		@Prompt
		@PreAuthorize("hasRole('ADJUSTER')")
		public PromptResponse prompt(PromptRequest request, Authentication authentication,
				@AuthenticationPrincipal UserDetails user, AcpIdentity identity, SyncPromptContext context) {
			String text = (request.prompt().get(0) instanceof TextContent content) ? content.text() : "";
			Authentication held = SecurityContextHolder.getContext().getAuthentication();
			String who = authentication.getName() + "/" + user.getUsername() + "/" + identity.subject() + "/"
					+ ((held != null) ? held.getName() : "-");
			if (text.startsWith("as ")) {
				String expected = text.substring(3);
				if (!who.equals(expected + "/" + expected + "/" + expected + "/" + expected)) {
					mismatches.add(text + " saw " + who);
				}
				return PromptResponse.endTurn();
			}
			seen.add("prompt:" + who);
			if (text.equals("pay out")) {
				Attributed<AcpSchema.RequestPermissionResponse> answer = context.client()
					.requestPermissionAttributed(new AcpSchema.RequestPermissionRequest(context.getSessionId(),
							new AcpSchema.ToolCallUpdate("pay-1", "Pay out the claim", AcpSchema.ToolKind.EXECUTE,
									AcpSchema.ToolCallStatus.PENDING),
							List.of(new AcpSchema.PermissionOption("allow", "Allow",
									AcpSchema.PermissionOptionKind.ALLOW_ONCE))));
				AcpIdentity answerer = answer.identity();
				seen.add("answered:" + ((answerer != null) ? answerer.subject() : "-") + " turn:"
						+ context.getIdentity().subject());
			}
			return PromptResponse.endTurn();
		}

	}

	/** The application's permission handler: the request waits for a supervisor. */
	static class Supervisor implements AcpPermissionHandler {

		final BlockingQueue<AcpReply<AcpSchema.RequestPermissionResponse>> waiting = new LinkedBlockingQueue<>();

		@Override
		public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = AcpReply.create();
			waiting.add(reply);
			return reply.await();
		}

	}

	/** The browser's API; a member class, so the configuration registers it. */
	@RestController
	static class ClaimsController {

		private final AcpSyncClient client;

		private final Supervisor supervisor;

		ClaimsController(AcpSyncClient client, Supervisor supervisor) {
			this.client = client;
			this.supervisor = supervisor;
		}

		@PostMapping("/claims")
		String open() {
			return client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
		}

		@PostMapping("/claims/{id}/prompt")
		String prompt(@PathVariable("id") String id, @RequestBody String text) {
			try {
				return client.prompt(new PromptRequest(id, List.of(new TextContent(text)))).stopReason().toString();
			}
			catch (AcpError error) {
				return "error:" + error.getCode();
			}
		}

		@PostMapping("/claims/{id}/cancel")
		String cancel(@PathVariable("id") String id) {
			client.cancel(new AcpSchema.CancelNotification(id));
			return "sent";
		}

		/** A supervisor approves the oldest waiting permission request, as herself. */
		@PostMapping("/approvals")
		String approve() throws InterruptedException {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = supervisor.waiting.poll(10, TimeUnit.SECONDS);
			if (reply == null) {
				return "nothing waiting";
			}
			reply.complete(new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionSelected("allow")));
			return "approved";
		}

	}

}
