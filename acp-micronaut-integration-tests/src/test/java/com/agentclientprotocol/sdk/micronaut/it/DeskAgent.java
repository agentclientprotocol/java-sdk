/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Cancel;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.utils.SecurityService;
import org.jspecify.annotations.Nullable;

/**
 * The claims desk's agent, in place of the {@link ClaimsAgent} with {@code desk.agent=true}: it
 * records who each handler call was for, as its {@code Authentication} and {@code Principal}
 * parameters, its {@code AcpIdentity} and the application's {@code SecurityService} saw it. A
 * prompt {@code "as bob"} checks that all four are bob and records only a mismatch; a prompt
 * {@code "pay out"} asks permission, and records who answered and whose turn it was.
 */
@AcpAgent(name = "claims-desk", version = "1.0")
@Replaces(ClaimsAgent.class)
@Requires(property = DeskAgent.ENABLED, value = "true")
public class DeskAgent {

	static final String ENABLED = "desk.agent";

	/** What each handler call saw, in order. */
	final List<String> seen = new CopyOnWriteArrayList<>();

	/** The {@code login} attribute of each new session's authentication. */
	final List<Object> logins = new CopyOnWriteArrayList<>();

	/** The prompts that saw another user than their text named. */
	final List<String> mismatches = new CopyOnWriteArrayList<>();

	/** The handler calls that found an HTTP request on their thread, and whose it was. */
	final List<String> inheritedRequests = new CopyOnWriteArrayList<>();

	private final SecurityService security;

	DeskAgent(SecurityService security) {
		this.security = security;
	}

	@NewSession
	AcpSchema.NewSessionResponse newSession(AcpSchema.NewSessionRequest request, @Nullable Authentication user) {
		seen.add("new:" + describe(user));
		if (user != null) {
			logins.add(user.getAttributes().get("login"));
		}
		return new AcpSchema.NewSessionResponse("claim-" + UUID.randomUUID(), null, null);
	}

	@Cancel
	void cancel(AcpSchema.CancelNotification notification, @Nullable Authentication user) {
		seen.add("cancel:" + name(user));
	}

	@Prompt
	AcpSchema.PromptResponse prompt(AcpSchema.PromptRequest request, @Nullable Authentication user,
			@Nullable Principal principal, @Nullable AcpIdentity identity, SyncPromptContext context) {
		String text = request.text();
		String who = name(user) + "/" + ((principal != null) ? principal.getName() : "-") + "/"
				+ ((identity != null) ? identity.subject() : "-") + "/" + security.username().orElse("-");
		ServerRequestContext.currentRequest()
			.ifPresent(inherited -> inheritedRequests.add(text + " ran with the request of "
					+ inherited.getUserPrincipal().map(Principal::getName).orElse("-")));
		if (text.startsWith("as ")) {
			String expected = text.substring(3);
			if (!who.equals(String.join("/", expected, expected, expected, expected))) {
				mismatches.add(text + " saw " + who);
			}
			return AcpSchema.PromptResponse.endTurn();
		}
		seen.add("prompt:" + who + "/" + security.hasRole("ADJUSTER"));
		if (text.equals("pay out")) {
			Attributed<AcpSchema.RequestPermissionResponse> answer = context.client()
				.requestPermissionAttributed(new AcpSchema.RequestPermissionRequest(context.getSessionId(),
						new AcpSchema.ToolCallUpdate("pay-1", "Pay out the claim", AcpSchema.ToolKind.EXECUTE,
								AcpSchema.ToolCallStatus.PENDING),
						List.of(new AcpSchema.PermissionOption("allow", "Allow",
								AcpSchema.PermissionOptionKind.ALLOW_ONCE))));
			AcpIdentity answerer = answer.identity();
			AcpIdentity turn = context.getIdentity();
			seen.add("answered:" + ((answerer != null) ? answerer.subject() : "-") + " turn:"
					+ ((turn != null) ? turn.subject() : "-"));
		}
		return AcpSchema.PromptResponse.endTurn();
	}

	private static String name(@Nullable Authentication user) {
		return (user != null) ? user.getName() : "-";
	}

	private static String describe(@Nullable Authentication user) {
		return (user != null) ? user.getName() + "/" + user.getRoles() + "/" + user.getAttributes().get("iss") : "-";
	}

}
