/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.security.utils.SecurityService;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk in process with micronaut-security: the user of each REST request reaches the
 * {@code @AcpAgent}'s handler through the application's one in-process client, as an
 * {@code Authentication} parameter, a {@code Principal}, an {@code AcpIdentity}, and through the
 * application's {@code SecurityService}, for the length of the handler only; a supervisor answers
 * an adjuster's permission request on her own request; and a claim is its creator's.
 */
@MicronautTest(environments = "desk")
class InProcessSecurityAcceptanceTest {

	@Inject
	EmbeddedServer server;

	@Inject
	DeskAgent agent;

	@Inject
	ApplicationContext context;

	private DeskBrowser browser;

	private final ExecutorService browsers = Executors.newFixedThreadPool(12);

	@BeforeEach
	void clear() {
		browser = new DeskBrowser(server.getPort());
		agent.seen.clear();
		agent.mismatches.clear();
		agent.inheritedRequests.clear();
	}

	@AfterEach
	void close() {
		browsers.shutdownNow();
	}

	@Test
	void bobsRequestReachesTheHandlerAsBobAndTheHandlerThreadsHoldNoOneAfter() throws Exception {
		String claim = browser.post("bob", "/claims", "");

		assertThat(browser.post("bob", "/claims/" + claim + "/prompt", "look")).isEqualTo("end_turn");

		assertThat(agent.seen).containsExactly("new:bob/[ADJUSTER]/" + Accounts.DESK, "prompt:bob/bob/bob/bob/true");
		assertThat(handlerThreadsUsers()).containsOnly("-");
	}

	@Test
	void aSupervisorAnswersAnAdjustersPermissionRequestOnHerOwnRequest() throws Exception {
		String claim = browser.post("bob", "/claims", "");

		CompletableFuture<String> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> browser.post("bob", "/claims/" + claim + "/prompt", "pay out")), browsers);
		assertThat(browser.post(Accounts.USER, "/approvals", "")).isEqualTo("approved");

		assertThat(bobsTurn.get(DeskBrowser.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo("end_turn");
		assertThat(agent.seen).containsExactly("new:bob/[ADJUSTER]/" + Accounts.DESK, "prompt:bob/bob/bob/bob/true",
				"answered:alice turn:bob");
	}

	@Test
	void anotherAdjusterCannotUseAClaimByItsId() throws Exception {
		String bobs = browser.post("bob", "/claims", "");

		assertThat(browser.post("carol", "/claims/" + bobs + "/prompt", "look"))
			.isEqualTo("error:" + AcpErrorCodes.RESOURCE_NOT_FOUND);
		assertThat(browser.post("carol", "/claims/" + bobs + "/cancel", "")).isEqualTo("sent");
		assertThat(browser.post("bob", "/claims/" + bobs + "/cancel", "")).isEqualTo("sent");

		// Bob's cancel, sent after carol's, is handled; carol's was dropped before any handler.
		long deadline = System.nanoTime() + DeskBrowser.TIMEOUT.toNanos();
		while (!agent.seen.contains("cancel:bob") && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		Thread.sleep(200);
		assertThat(agent.seen).containsExactly("new:bob/[ADJUSTER]/" + Accounts.DESK, "cancel:bob");
	}

	/**
	 * Each user's turns run as that user, never another's, and each REST request still runs as its
	 * own user after its in-process call returns: the controller checks its thread's
	 * {@code SecurityService}, current request and {@code PropagatedContext} (the same context as
	 * before the call, holding no handler's user) and answers {@code leaked: ..} otherwise. No
	 * handler ran with a request's context on its thread.
	 */
	@Test
	void concurrentUsersNeverSeeEachOthersIdentity() throws Exception {
		List<Future<?>> users = new ArrayList<>();
		for (String user : List.of("bob", "carol", "dave")) {
			for (int session = 0; session < 4; session++) {
				users.add(browsers.submit(() -> {
					String claim = browser.post(user, "/claims", "");
					for (int i = 0; i < 25; i++) {
						assertThat(browser.post(user, "/claims/" + claim + "/prompt", "as " + user))
							.isEqualTo("end_turn");
					}
					return null;
				}));
			}
		}
		for (Future<?> user : users) {
			user.get(120, TimeUnit.SECONDS);
		}

		assertThat(agent.mismatches).isEmpty();
		assertThat(agent.inheritedRequests).isEmpty();
		assertThat(handlerThreadsUsers()).containsOnly("-");
	}

	/**
	 * Who each of the four handler threads holds now, between calls, as the application's
	 * {@code SecurityService} reads it: "-" for no one.
	 */
	private List<String> handlerThreadsUsers() throws Exception {
		ExecutorService handlers = context.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.VIRTUAL));
		SecurityService security = context.getBean(SecurityService.class);
		CyclicBarrier everyThread = new CyclicBarrier(4);
		List<Future<String>> held = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			held.add(handlers.submit(() -> {
				everyThread.await(10, TimeUnit.SECONDS);
				return PropagatedContext.find().isPresent() ? "propagated context left"
						: security.username().orElse("-");
			}));
		}
		List<String> users = new ArrayList<>();
		for (Future<String> each : held) {
			users.add(each.get(10, TimeUnit.SECONDS));
		}
		return users;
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
