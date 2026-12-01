/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.annotation.SetSessionMode;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.integration.AcpPermissionHandler;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import io.micronaut.security.utils.SecurityService;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/**
 * Beans for the security tests, each switched on by its own property, and present only with
 * micronaut-security on the classpath: the other tests of the module run without it and must not
 * load them.
 */
final class SecurityTestBeans {

	static final String AGENT = "test.security.agent";

	static final String MEMBERS = "test.security.members";

	static final String SUPERVISOR = "test.security.supervisor";

	static final String ACCOUNTS = "test.security.accounts";

	private SecurityTestBeans() {
	}

	/**
	 * An agent that records who each handler call saw: the {@code Authentication} parameter, the
	 * {@code Principal} parameter, and the application's {@code SecurityService}.
	 */
	@Singleton
	@AcpAgent(name = "identity-agent", version = "1.0")
	@Requires(classes = SecurityService.class)
	@Requires(property = AGENT, value = "true")
	static class IdentityAgent {

		final List<String> seen = new CopyOnWriteArrayList<>();

		private final SecurityService security;

		IdentityAgent(SecurityService security) {
			this.security = security;
		}

		@NewSession
		AcpSchema.NewSessionResponse newSession(AcpSchema.NewSessionRequest request, @Nullable Authentication user) {
			seen.add("new:" + name(user));
			return new AcpSchema.NewSessionResponse("s-" + UUID.randomUUID(), null, null);
		}

		@Prompt
		AcpSchema.PromptResponse prompt(AcpSchema.PromptRequest request, @Nullable Authentication user,
				@Nullable Principal principal, SyncPromptContext context) {
			if (request.text().equals("pay out")) {
				Attributed<AcpSchema.RequestPermissionResponse> answer = context.client()
					.requestPermissionAttributed(new AcpSchema.RequestPermissionRequest(context.getSessionId(),
							new AcpSchema.ToolCallUpdate("pay-1", "Pay out the claim", AcpSchema.ToolKind.EXECUTE,
									AcpSchema.ToolCallStatus.PENDING),
							List.of(new AcpSchema.PermissionOption("allow", "Allow",
									AcpSchema.PermissionOptionKind.ALLOW_ONCE))));
				seen.add("answered:" + subject(answer.identity()) + " turn:" + subject(context.getIdentity()));
				return AcpSchema.PromptResponse.endTurn();
			}
			Object issuer = (user != null) ? user.getAttributes().get("iss") : null;
			seen.add("prompt:" + name(user) + "/" + (principal == user) + "/" + security.username().orElse("-") + "/"
					+ security.hasRole("ADJUSTER") + "/" + ((user != null) ? user.getRoles() : "-") + "/"
					+ ((issuer != null) ? issuer : "-"));
			return AcpSchema.PromptResponse.endTurn();
		}

		@SetSessionMode
		Mono<AcpSchema.SetSessionModeResponse> setMode(AcpSchema.SetSessionModeRequest request) {
			return Mono.deferContextual(context -> {
				seen.add("mode:" + ReactorPropagation.findContextElement(context, AcpPropagatedIdentity.class)
					.map(element -> name(element.authentication()))
					.orElse("(no element)"));
				return Mono.just(new AcpSchema.SetSessionModeResponse());
			});
		}

		private static String name(@Nullable Authentication user) {
			return (user != null) ? user.getName() : "-";
		}

		private static String subject(@Nullable AcpIdentity identity) {
			return (identity != null) ? identity.subject() : "-";
		}

	}

	/** Permission requests wait for a supervisor, who completes them on her own request. */
	@Singleton
	@Requires(classes = SecurityService.class)
	@Requires(property = SUPERVISOR, value = "true")
	static class Supervisor implements AcpPermissionHandler {

		final BlockingQueue<AcpReply<AcpSchema.RequestPermissionResponse>> waiting = new LinkedBlockingQueue<>();

		@Override
		public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = AcpReply.create();
			waiting.add(reply);
			return reply.await();
		}

	}

	/** Every adjuster works on every session. */
	@Singleton
	@Requires(classes = SecurityService.class)
	@Requires(property = MEMBERS, value = "true")
	static class Adjusters implements AcpSessionAccess {

		@Override
		public boolean permits(String sessionId, String method, @Nullable AcpIdentity owner,
				@Nullable AcpIdentity identity) {
			return owner == null || owner.equals(identity) || (identity != null && identity.hasAuthority("ADJUSTER"));
		}

	}

	/** Bob and carol, adjusters, signing in with HTTP basic authentication; issued by the desk. */
	@Singleton
	@Requires(classes = SecurityService.class)
	@Requires(property = ACCOUNTS, value = "true")
	static class Accounts<B> implements HttpRequestAuthenticationProvider<B> {

		@Override
		public AuthenticationResponse authenticate(@Nullable HttpRequest<B> request,
				AuthenticationRequest<String, String> authRequest) {
			String user = authRequest.getIdentity();
			boolean known = List.of("bob", "carol").contains(user) && "secret".equals(authRequest.getSecret());
			return known ? AuthenticationResponse.success(user, List.of("ADJUSTER"), Map.of("iss", "https://desk"))
					: AuthenticationResponse.failure();
		}

	}

}
