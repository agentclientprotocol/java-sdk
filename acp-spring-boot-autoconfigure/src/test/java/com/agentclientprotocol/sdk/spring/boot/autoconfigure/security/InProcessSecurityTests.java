/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk in process with Spring Security: the user of each REST request reaches the
 * {@code @AcpAgent}'s handler through the application's one in-process client, as an
 * {@code Authentication} parameter, an {@code @AuthenticationPrincipal}, an {@code AcpIdentity}, and
 * in the {@code SecurityContextHolder} for the length of the handler only; method security on the
 * agent decides on that user; a supervisor answers an adjuster's permission request on her own
 * request; and a claim is its creator's.
 */
@SpringBootTest(classes = ClaimsDeskApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=in-process",
				"spring.acp.agent.handler-executor=deskHandlers" })
class InProcessSecurityTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(20);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	@LocalServerPort
	private int port;

	@Autowired
	private ClaimsDeskApplication.DeskAgent agent;

	@Autowired
	private ExecutorService deskHandlers;

	private final ExecutorService browsers = Executors.newFixedThreadPool(8);

	@BeforeEach
	void clear() {
		agent.seen().clear();
		agent.mismatches().clear();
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
		assertThat(handlerThreadsAuthentications()).containsOnlyNulls();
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

	@Test
	void concurrentUsersNeverSeeEachOthersIdentity() throws Exception {
		List<Future<?>> users = new ArrayList<>();
		for (String user : List.of("bob", "carol")) {
			for (int session = 0; session < 3; session++) {
				users.add(browsers.submit(() -> {
					String claim = post(user, "/claims", "");
					for (int i = 0; i < 15; i++) {
						assertThat(post(user, "/claims/" + claim + "/prompt", "as " + user)).isEqualTo("end_turn");
					}
					return null;
				}));
			}
		}
		for (Future<?> user : users) {
			user.get(60, TimeUnit.SECONDS);
		}

		assertThat(agent.mismatches()).isEmpty();
		assertThat(handlerThreadsAuthentications()).containsOnlyNulls();
	}

	/** The authentication each of the four handler threads holds now, between calls. */
	private List<Authentication> handlerThreadsAuthentications() throws Exception {
		CyclicBarrier everyThread = new CyclicBarrier(4);
		List<Future<Authentication>> held = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			held.add(deskHandlers.submit(() -> {
				everyThread.await(10, TimeUnit.SECONDS);
				return SecurityContextHolder.getContext().getAuthentication();
			}));
		}
		List<Authentication> authentications = new ArrayList<>();
		for (Future<Authentication> each : held) {
			authentications.add(each.get(10, TimeUnit.SECONDS));
		}
		return authentications;
	}

	private String post(String user, String path, String body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
			.timeout(TIMEOUT)
			.header("Authorization",
					"Basic " + Base64.getEncoder().encodeToString((user + ":secret").getBytes(StandardCharsets.UTF_8)))
			.header("Content-Type", "text/plain")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(path + " as " + user).isEqualTo(200);
		return response.body();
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
