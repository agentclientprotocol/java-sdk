/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/** The desk's browser: REST requests signed in with HTTP basic authentication. */
final class DeskBrowser {

	static final Duration TIMEOUT = Duration.ofSeconds(20);

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	private final int port;

	DeskBrowser(int port) {
		this.port = port;
	}

	/**
	 * POSTs {@code body} to {@code path} as {@code user}, whose password is the accounts' one.
	 * @return the response body, after asserting a 200
	 */
	String post(String user, String path, String body) throws Exception {
		String password = Accounts.USER.equals(user) ? Accounts.PASSWORD : "secret";
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
			.timeout(TIMEOUT)
			.header("Authorization", basic(user, password))
			.header("Content-Type", "text/plain")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(path + " as " + user).isEqualTo(200);
		return response.body();
	}

	static String basic(String user, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
	}

}
