/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk in process with Spring Security: the user of each REST request reaches the
 * {@code @AcpAgent}'s handler through the application's one in-process client, as an
 * {@code Authentication} parameter, an {@code @AuthenticationPrincipal}, an {@code AcpIdentity}, and
 * in the {@code SecurityContextHolder} for the length of the handler only; method security on the
 * agent decides on that user; a supervisor answers an adjuster's permission request on her own
 * request; and a claim is its creator's. Concurrent users never cross, and neither handlers nor REST
 * requests see another request's state.
 */
@SpringBootTest(classes = ClaimsDeskApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=in-process",
				"spring.acp.agent.handler-executor=deskHandlers" })
class InProcessSecurityTests {

	private static final Duration TIMEOUT = DeskBrowser.TIMEOUT;

	@LocalServerPort
	private int port;

	@Autowired
	private ClaimsDeskApplication.DeskAgent agent;

	@Autowired
	@Qualifier("deskHandlerThreads")
	private ExecutorService deskHandlers;

	@Autowired
	private ClaimsDeskApplication.ClaimsController controller;

	private final ExecutorService browsers = Executors.newFixedThreadPool(8);

	private DeskBrowser browser;

	@BeforeEach
	void clear() {
		browser = new DeskBrowser(port);
		agent.seen().clear();
		agent.mismatches().clear();
		agent.inherited().clear();
		controller.replaced.clear();
	}

	@AfterEach
	void close() {
		browsers.shutdownNow();
	}

	@Test
	void bobsRequestReachesTheHandlerAsBobAndTheHandlerThreadIsClearAfter() throws Exception {
		String claim = post("bob", "/claims", "");

		assertThat(post("bob", "/claims/" + claim + "/prompt", "look")).isEqualTo("end_turn");

		assertThat(agent.seen()).containsExactly("new:bob", "prompt:bob/bob/bob/bob");
		assertThat(DeskBrowser.handlerThreadsState(deskHandlers)).containsOnly("clean");
	}

	@Test
	void methodSecurityOnTheAgentRefusesAUserWithoutTheRole() throws Exception {
		String claim = post("dave", "/claims", "");

		assertThat(post("dave", "/claims/" + claim + "/prompt", "look"))
			.isEqualTo("error:" + AcpErrorCodes.INTERNAL_ERROR);

		assertThat(agent.seen()).containsExactly("new:dave");
	}

	@Test
	void aSupervisorAnswersAnAdjustersPermissionRequestOnHerOwnRequest() throws Exception {
		String claim = post("bob", "/claims", "");

		CompletableFuture<String> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> post("bob", "/claims/" + claim + "/prompt", "pay out")), browsers);
		assertThat(post("alice", "/approvals", "")).isEqualTo("approved");

		assertThat(bobsTurn.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo("end_turn");
		assertThat(agent.seen()).containsExactly("new:bob", "prompt:bob/bob/bob/bob", "answered:alice turn:bob");
	}

	@Test
	void anotherAdjusterCannotUseAClaimByItsId() throws Exception {
		String bobs = post("bob", "/claims", "");

		assertThat(post("carol", "/claims/" + bobs + "/prompt", "look"))
			.isEqualTo("error:" + AcpErrorCodes.RESOURCE_NOT_FOUND);
		assertThat(post("carol", "/claims/" + bobs + "/cancel", "")).isEqualTo("sent");
		assertThat(post("bob", "/claims/" + bobs + "/cancel", "")).isEqualTo("sent");

		// Bob's cancel, sent after carol's, is handled; carol's was dropped before any handler.
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (!agent.seen().contains("cancel:bob") && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		Thread.sleep(200);
		assertThat(agent.seen()).containsExactly("new:bob", "cancel:bob");
	}

	/**
	 * Each user's turns run as that user, in a security context of the handler's own, with no
	 * request's attributes, locale or MDC on the handler thread; each REST request's thread holds
	 * exactly its own state after its in-process call, in the same instances (the controller
	 * answers {@code leaked: ..} otherwise); the handler threads hold nothing after.
	 */
	@Test
	void concurrentUsersNeverSeeEachOthersIdentity() throws Exception {
		browser.concurrentTurns(15);

		assertThat(agent.mismatches()).isEmpty();
		assertThat(agent.inherited()).isEmpty();
		assertThat(controller.replaced).isEmpty();
		assertThat(DeskBrowser.handlerThreadsState(deskHandlers)).containsOnly("clean");
	}

	private String post(String user, String path, String body) throws Exception {
		return browser.post(user, path, body);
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
