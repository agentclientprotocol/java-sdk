/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import io.quarkus.test.QuarkusUnitTest;

import static org.assertj.core.api.Assertions.assertThat;

/** The claims desk's test application and a browser for it. */
final class Desk {

	static final Duration TIMEOUT = Duration.ofSeconds(20);

	/** The users, their password {@code secret}, and their roles. */
	static final String[][] USERS = { { "bob", "adjuster" }, { "carol", "adjuster" }, { "alice", "supervisor" },
			{ "dave", "clerk" } };

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	private Desk() {
	}

	/**
	 * The in-process desk: the agent, the supervisor and the REST API, behind basic authentication
	 * with the desk's users.
	 * @param more further classes of the application
	 * @return the test application
	 */
	static QuarkusUnitTest inProcess(Class<?>... more) {
		return withUsers(new QuarkusUnitTest()
			.withApplicationRoot(jar -> jar
				.addClasses(Desk.class, ClaimsDesk.DeskAgent.class, ClaimsDesk.Supervisor.class,
						ClaimsDesk.ClaimsResource.class)
				.addClasses(more))
			.overrideConfigKey("quarkus.acp.agent.transport.type", "in-process")
			.overrideConfigKey("quarkus.http.auth.permission.desk.paths", "/claims,/claims/*,/approvals")
			.overrideConfigKey("quarkus.http.auth.permission.desk.policy", "authenticated"));
	}

	/**
	 * Basic authentication with the desk's users, password {@code secret}.
	 * @param app the test application
	 * @return the application
	 */
	static QuarkusUnitTest withUsers(QuarkusUnitTest app) {
		app.overrideConfigKey("quarkus.http.auth.basic", "true")
			.overrideConfigKey("quarkus.security.users.embedded.enabled", "true")
			.overrideConfigKey("quarkus.security.users.embedded.plain-text", "true");
		for (String[] user : USERS) {
			app.overrideConfigKey("quarkus.security.users.embedded.users." + user[0], "secret")
				.overrideConfigKey("quarkus.security.users.embedded.roles." + user[0], user[1]);
		}
		return app;
	}

	static Map<String, String> basic(String user) {
		return Map.of("Authorization",
				"Basic " + Base64.getEncoder().encodeToString((user + ":secret").getBytes(StandardCharsets.UTF_8)));
	}

	/**
	 * Posts as a user, expecting 200.
	 * @param base the application's root
	 * @param user the user
	 * @param path the path, without a leading slash
	 * @param body the body
	 * @return the response body
	 */
	static String post(URI base, String user, String path, String body) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
			.timeout(TIMEOUT)
			.header("Content-Type", "text/plain")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		basic(user).forEach(request::header);
		HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(path + " as " + user).isEqualTo(200);
		return response.body();
	}

}
