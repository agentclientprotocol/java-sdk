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
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application's {@code AcpSessionAccess} bean replaces the default check: on this desk every
 * adjuster works on every claim, so carol prompts bob's claim, as herself.
 */
@SpringBootTest(classes = ClaimsDeskApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=in-process",
				"spring.acp.agent.handler-executor=deskHandlers", "desk.members=true" })
class InProcessMembershipTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(20);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	@LocalServerPort
	private int port;

	@Autowired
	private ClaimsDeskApplication.DeskAgent agent;

	@Test
	void aMemberPromptsAnotherMembersClaimAsHerself() throws Exception {
		String bobs = post("bob", "/claims", "");

		assertThat(post("carol", "/claims/" + bobs + "/prompt", "look")).isEqualTo("end_turn");

		assertThat(agent.seen()).containsExactly("new:bob", "prompt:carol/carol/carol/carol");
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

}
