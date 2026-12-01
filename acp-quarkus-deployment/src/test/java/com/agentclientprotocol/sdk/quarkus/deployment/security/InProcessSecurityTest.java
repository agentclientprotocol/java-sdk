/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ManagedContext;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.test.QuarkusUnitTest;
import io.quarkus.test.common.http.TestHTTPResource;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk in process with Quarkus security: the user of each REST request reaches the
 * {@code @AcpAgent}'s handler through the application's one in-process client, as a
 * {@code SecurityIdentity} parameter, a {@code Principal}, an {@code AcpIdentity}, and in the
 * handler's own request context, where an injected {@code SecurityIdentity} reads it;
 * {@code @RolesAllowed} on the agent decides on that user; a supervisor answers an adjuster's
 * permission request on her own request; a claim is its creator's; and the request that sent keeps
 * its own user, also when many users send at once.
 */
class InProcessSecurityTest {

	@RegisterExtension
	static final QuarkusUnitTest app = Desk.inProcess();

	@TestHTTPResource("/")
	URI base;

	@Inject
	ClaimsDesk.DeskAgent agent;

	@Inject
	AcpIdentityScope scope;

	@Inject
	CurrentIdentityAssociation association;

	private ExecutorService browsers;

	@BeforeEach
	void clear() {
		browsers = Executors.newFixedThreadPool(8);
		agent.seen.clear();
		agent.mismatches.clear();
	}

	@AfterEach
	void close() {
		browsers.shutdownNow();
	}

	@Test
	void bobsRequestReachesTheHandlerAsBob() throws Exception {
		String claim = Desk.post(base, "bob", "claims", "");

		assertThat(Desk.post(base, "bob", "claims/" + claim + "/prompt", "look")).isEqualTo("end_turn as bob");

		assertThat(agent.seen).containsExactly("new:bob", "prompt:bob/bob/bob/bob [adjuster]");
	}

	@Test
	void rolesAllowedOnTheAgentRefusesAUserWithoutTheRole() throws Exception {
		String claim = Desk.post(base, "dave", "claims", "");

		assertThat(Desk.post(base, "dave", "claims/" + claim + "/prompt", "look"))
			.isEqualTo("error:" + AcpErrorCodes.INTERNAL_ERROR + " as dave");

		assertThat(agent.seen).containsExactly("new:dave");
	}

	@Test
	void aSupervisorAnswersAnAdjustersPermissionRequestOnHerOwnRequest() throws Exception {
		String claim = Desk.post(base, "bob", "claims", "");

		CompletableFuture<String> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> Desk.post(base, "bob", "claims/" + claim + "/prompt", "pay out")), browsers);
		assertThat(Desk.post(base, "alice", "approvals", "")).isEqualTo("approved");

		assertThat(bobsTurn.get(Desk.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo("end_turn as bob");
		assertThat(agent.seen).containsExactly("new:bob", "prompt:bob/bob/bob/bob [adjuster]",
				"answered:alice turn:bob");
	}

	@Test
	void anotherAdjusterCannotUseAClaimByItsId() throws Exception {
		String bobs = Desk.post(base, "bob", "claims", "");

		assertThat(Desk.post(base, "carol", "claims/" + bobs + "/prompt", "look"))
			.isEqualTo("error:" + AcpErrorCodes.RESOURCE_NOT_FOUND + " as carol");
		assertThat(Desk.post(base, "carol", "claims/" + bobs + "/cancel", "")).isEqualTo("sent");
		assertThat(Desk.post(base, "bob", "claims/" + bobs + "/cancel", "")).isEqualTo("sent");

		// Bob's cancel, sent after carol's, is handled; carol's was dropped before any handler.
		long deadline = System.nanoTime() + Desk.TIMEOUT.toNanos();
		while (!agent.seen.contains("cancel:bob") && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		Thread.sleep(200);
		assertThat(agent.seen).containsExactly("new:bob", "cancel:bob");
	}

	@Test
	void concurrentUsersNeverSeeEachOthersIdentity() throws Exception {
		List<Future<?>> users = new ArrayList<>();
		for (String user : List.of("bob", "carol")) {
			for (int session = 0; session < 4; session++) {
				users.add(browsers.submit(() -> {
					String claim = Desk.post(base, user, "claims", "");
					for (int i = 0; i < 25; i++) {
						assertThat(Desk.post(base, user, "claims/" + claim + "/prompt", "as " + user))
							.isEqualTo("end_turn as " + user);
					}
					return null;
				}));
			}
		}
		for (Future<?> user : users) {
			user.get(60, TimeUnit.SECONDS);
		}

		assertThat(agent.mismatches).isEmpty();
	}

	@Test
	void theHandlersScopeLeavesNothingBehindOnItsThread() throws Exception {
		SecurityIdentity bob = user("bob");
		SecurityIdentity alice = user("alice");
		ManagedContext requestContext = Arc.container().requestContext();
		ExecutorService plain = Executors.newSingleThreadExecutor();
		try {
			// A thread without a request context: the handler gets one, and none remains.
			assertThat(plain.submit(() -> {
				String inside;
				try (AcpIdentityScope.Scope ignored = scope.open(new AcpIdentity("bob", null, Set.of(), bob))) {
					inside = association.getIdentity().getPrincipal().getName();
				}
				return inside + " then " + requestContext.isActive();
			}).get(10, TimeUnit.SECONDS)).isEqualTo("bob then false");

			// A thread whose request context holds alice: the handler is bob in its own context,
			// and alice's context is back after, still hers.
			assertThat(plain.submit(() -> {
				requestContext.activate();
				try {
					association.setIdentity(alice);
					String inside;
					try (AcpIdentityScope.Scope ignored = scope.open(new AcpIdentity("bob", null, Set.of(), bob))) {
						inside = association.getIdentity().getPrincipal().getName();
					}
					return inside + " then " + association.getIdentity().getPrincipal().getName();
				}
				finally {
					requestContext.terminate();
				}
			}).get(10, TimeUnit.SECONDS)).isEqualTo("bob then alice");

			// A message for no one runs as the anonymous user, not as a user left on the thread.
			assertThat(plain.submit(() -> {
				try (AcpIdentityScope.Scope ignored = scope.open(null)) {
					return association.getIdentity().isAnonymous();
				}
			}).get(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			plain.shutdownNow();
		}
	}

	private static SecurityIdentity user(String name) {
		return QuarkusSecurityIdentity.builder().setPrincipal(new QuarkusPrincipal(name)).build();
	}

	private static <T> T call(java.util.concurrent.Callable<T> call) {
		try {
			return call.call();
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

}
