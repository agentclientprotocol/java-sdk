/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Cancel;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.integration.AcpPermissionHandler;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;

/**
 * The claims desk, in miniature, on Quarkus: a browser's REST requests, authenticated by Quarkus
 * security, go through the application's one in-process client to an {@code @AcpAgent}. Adjusters
 * (bob, carol) prompt; a supervisor (alice) answers the permission requests of their turns on her
 * own request; dave is signed in but no adjuster. With {@link MembersShareClaims} every adjuster may
 * work on every claim; by default a claim is its creator's. The test application lists the nested
 * classes it needs; adding this class would add them all.
 */
final class ClaimsDesk {

	private ClaimsDesk() {
	}

	/** The agent: every prompt is an adjuster's, by {@code @RolesAllowed}. */
	@AcpAgent(name = "claims-desk", version = "1.0")
	public static class DeskAgent {

		/** What each handler call saw, in order. */
		final List<String> seen = new CopyOnWriteArrayList<>();

		/** Who each prompt's text named and who the handler saw, when they differ. */
		final List<String> mismatches = new CopyOnWriteArrayList<>();

		/** The user as the agent's other beans see it: Quarkus's request-scoped proxy. */
		@Inject
		SecurityIdentity current;

		@NewSession
		public NewSessionResponse newSession(SecurityIdentity identity) {
			seen.add("new:" + identity.getPrincipal().getName());
			return new NewSessionResponse("claim-" + UUID.randomUUID(), null, null);
		}

		@Cancel
		public void cancel(AcpSchema.CancelNotification notification, SecurityIdentity identity) {
			seen.add("cancel:" + identity.getPrincipal().getName());
		}

		@Prompt
		@RolesAllowed("adjuster")
		public PromptResponse prompt(PromptRequest request, SecurityIdentity identity, Principal principal,
				AcpIdentity acpIdentity, SyncPromptContext context) {
			String text = (request.prompt().get(0) instanceof TextContent content) ? content.text() : "";
			String who = identity.getPrincipal().getName() + "/" + principal.getName() + "/" + acpIdentity.subject()
					+ "/" + current.getPrincipal().getName();
			if (text.startsWith("as ")) {
				String expected = text.substring(3);
				if (!who.equals(expected + "/" + expected + "/" + expected + "/" + expected)) {
					mismatches.add(text + " saw " + who);
				}
				return PromptResponse.endTurn();
			}
			seen.add("prompt:" + who + " " + acpIdentity.authorities());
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
	@Singleton
	public static class Supervisor implements AcpPermissionHandler {

		final BlockingQueue<AcpReply<AcpSchema.RequestPermissionResponse>> waiting = new LinkedBlockingQueue<>();

		@Override
		public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = AcpReply.create();
			waiting.add(reply);
			return reply.await();
		}

	}

	/**
	 * The browser's API. Each call answers what the client returned, and after it whom the request
	 * itself still runs as: the agent never changes the user of the request that sent.
	 */
	@Path("/")
	public static class ClaimsResource {

		@Inject
		AcpSyncClient client;

		@Inject
		Supervisor supervisor;

		@Inject
		SecurityIdentity identity;

		@POST
		@Path("claims")
		public String open() {
			return client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
		}

		@POST
		@Path("claims/{id}/prompt")
		public String prompt(@PathParam("id") String id, String text) {
			String answer;
			try {
				answer = client.prompt(new PromptRequest(id, List.of(new TextContent(text)))).stopReason().toString();
			}
			catch (AcpError error) {
				answer = "error:" + error.getCode();
			}
			return answer + " as " + identity.getPrincipal().getName();
		}

		@POST
		@Path("claims/{id}/cancel")
		public String cancel(@PathParam("id") String id) {
			client.cancel(new AcpSchema.CancelNotification(id));
			return "sent";
		}

		/** A supervisor approves the oldest waiting permission request, as herself. */
		@POST
		@Path("approvals")
		public String approve() throws InterruptedException {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = supervisor.waiting.poll(10, TimeUnit.SECONDS);
			if (reply == null) {
				return "nothing waiting";
			}
			reply.complete(new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionSelected("allow")));
			return "approved";
		}

	}

}
