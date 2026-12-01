/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.integration.AcpPermissionHandler;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * The claims desk in miniature, in the {@code desk} environment: a browser's REST requests,
 * authenticated by micronaut-security, go through the application's one in-process client to the
 * {@link DeskAgent}. Adjusters (bob, carol) prompt; a supervisor (alice) answers the permission
 * requests of their turns on her own request. With {@code desk.members=true} every adjuster may
 * work on every claim; by default a claim is its creator's.
 */
final class DeskApplication {

	private DeskApplication() {
	}

	/** The application's permission handler: the request waits for a supervisor. */
	@Singleton
	@Requires(env = "desk")
	static class Supervisor implements AcpPermissionHandler {

		final BlockingQueue<AcpReply<AcpSchema.RequestPermissionResponse>> waiting = new LinkedBlockingQueue<>();

		@Override
		public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) {
			AcpReply<AcpSchema.RequestPermissionResponse> reply = AcpReply.create();
			waiting.add(reply);
			return reply.await();
		}

	}

	/** Every adjuster works on every claim. */
	@Singleton
	@Requires(env = "desk")
	@Requires(property = "desk.members", value = "true")
	static class AdjustersShareClaims implements AcpSessionAccess {

		@Override
		public boolean permits(String sessionId, String method, @Nullable AcpIdentity owner,
				@Nullable AcpIdentity identity) {
			return owner == null || owner.equals(identity) || (identity != null && identity.hasAuthority("ADJUSTER"));
		}

	}

	/**
	 * The browser's API. Blocking, as the in-process client is, so off the event loop; Micronaut
	 * propagates the request, and its user, to the executor's thread. On the I/O pool rather than
	 * {@code BLOCKING}: on JDK 21 {@code BLOCKING} is the virtual executor, which this test makes the
	 * agent's fixed pool of four handler threads, and controllers waiting there for the agent would
	 * take every thread its handlers need.
	 */
	@Controller
	@Requires(env = "desk")
	@Secured(SecurityRule.IS_AUTHENTICATED)
	@ExecuteOn(TaskExecutors.IO)
	@Consumes(MediaType.TEXT_PLAIN)
	@Produces(MediaType.TEXT_PLAIN)
	static class ClaimsController {

		private final AcpSyncClient client;

		private final Supervisor supervisor;

		ClaimsController(AcpSyncClient client, Supervisor supervisor) {
			this.client = client;
			this.supervisor = supervisor;
		}

		@Post("/claims")
		String open() {
			return client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
		}

		@Post("/claims/{id}/prompt")
		String prompt(String id, @Body String text) {
			try {
				return client.prompt(new AcpSchema.PromptRequest(id, List.of(new AcpSchema.TextContent(text))))
					.stopReason()
					.toString();
			}
			catch (AcpError error) {
				return "error:" + error.getCode();
			}
		}

		@Post("/claims/{id}/cancel")
		String cancel(String id) {
			client.cancel(new AcpSchema.CancelNotification(id));
			return "sent";
		}

		/** A supervisor approves the oldest waiting permission request, as herself. */
		@Post("/approvals")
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
