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
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.slf4j.MDC;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk's browsers: REST requests as a user, with Basic authentication and the user's own
 * {@code Accept-Language}, and many users' turns at once.
 */
final class DeskBrowser {

	static final Duration TIMEOUT = Duration.ofSeconds(20);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	/** Each user's language, so a request's locale on another thread says whose it is. */
	private static final Map<String, String> LANGUAGES = Map.of("bob", "en-GB", "carol", "fr-FR", "alice", "de-DE",
			"dave", "it-IT");

	private final int port;

	DeskBrowser(int port) {
		this.port = port;
	}

	/** Posts {@code body} to {@code path} as {@code user} and returns the answer, expecting 200. */
	String post(String user, String path, String body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
			.timeout(TIMEOUT)
			.header("Authorization",
					"Basic " + Base64.getEncoder().encodeToString((user + ":secret").getBytes(StandardCharsets.UTF_8)))
			.header("Accept-Language", LANGUAGES.getOrDefault(user, "en-US"))
			.header("Content-Type", "text/plain")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(path + " as " + user).isEqualTo(200);
		return response.body();
	}

	/**
	 * Bob and carol, three claims each, prompt {@code turns} times per claim, all at once, each
	 * prompt naming its user; every turn must end normally, which the controller's leak check
	 * ({@code leaked: ..}) would otherwise fail.
	 */
	void concurrentTurns(int turns) throws Exception {
		ExecutorService browsers = Executors.newFixedThreadPool(6);
		try {
			List<Future<?>> users = new ArrayList<>();
			for (String user : List.of("bob", "carol")) {
				for (int session = 0; session < 3; session++) {
					users.add(browsers.submit(() -> {
						String claim = post(user, "/claims", "");
						for (int i = 0; i < turns; i++) {
							assertThat(post(user, "/claims/" + claim + "/prompt", "as " + user)).isEqualTo("end_turn");
						}
						return null;
					}));
				}
			}
			for (Future<?> user : users) {
				user.get(120, TimeUnit.SECONDS);
			}
		}
		finally {
			browsers.shutdownNow();
		}
	}

	/**
	 * What each of the four handler threads holds now, between calls: its security context's
	 * user, request attributes, locale context and MDC; {@code clean} when it holds none.
	 */
	static List<String> handlerThreadsState(ExecutorService handlerThreads) throws Exception {
		CyclicBarrier everyThread = new CyclicBarrier(4);
		List<Future<String>> held = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			held.add(handlerThreads.submit(() -> {
				everyThread.await(10, TimeUnit.SECONDS);
				String state = ((SecurityContextHolder.getContext().getAuthentication() != null)
						? " security " + SecurityContextHolder.getContext().getAuthentication().getName() : "")
						+ ((RequestContextHolder.getRequestAttributes() != null) ? " request attributes" : "")
						+ ((LocaleContextHolder.getLocaleContext() != null) ? " locale" : "")
						+ ((MDC.getCopyOfContextMap() != null && !MDC.getCopyOfContextMap().isEmpty())
								? " MDC " + MDC.getCopyOfContextMap() : "");
				return state.isEmpty() ? "clean" : state.trim();
			}));
		}
		List<String> states = new ArrayList<>();
		for (Future<String> each : held) {
			states.add(each.get(10, TimeUnit.SECONDS));
		}
		return states;
	}

}
