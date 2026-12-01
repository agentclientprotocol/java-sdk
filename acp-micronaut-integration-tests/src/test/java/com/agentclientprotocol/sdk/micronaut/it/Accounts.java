/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * The secured tests' accounts, signing in with HTTP basic authentication: alice, a supervisor;
 * bob and carol, adjusters; dave, a clerk; all issued by the desk. The password
 * {@value #OTHER_PASSWORD} signs alice in as issued by another issuer: the same subject, another
 * user. Each authentication carries a {@code login} attribute that counts the authentications, so
 * a test can tell one request's from another's.
 */
@Singleton
@Requires(property = Accounts.ENABLED, value = "true")
class Accounts<B> implements HttpRequestAuthenticationProvider<B> {

	static final String ENABLED = "test.accounts";

	static final String USER = "alice";

	static final String PASSWORD = "wonderland";

	static final String OTHER_PASSWORD = "looking-glass";

	static final String DESK = "https://desk.example";

	static final String OTHER = "https://other.example";

	private static final Map<String, List<String>> ROLES = Map.of(USER, List.of("SUPERVISOR"), "bob",
			List.of("ADJUSTER"), "carol", List.of("ADJUSTER"), "dave", List.of("CLERK"));

	private final AtomicLong logins = new AtomicLong();

	@Override
	public AuthenticationResponse authenticate(@Nullable HttpRequest<B> request,
			AuthenticationRequest<String, String> authRequest) {
		String user = authRequest.getIdentity();
		String secret = authRequest.getSecret();
		String issuer = USER.equals(user) ? (PASSWORD.equals(secret) ? DESK : OTHER_PASSWORD.equals(secret) ? OTHER : null)
				: ("secret".equals(secret) ? DESK : null);
		if (issuer == null || !ROLES.containsKey(user)) {
			return AuthenticationResponse.failure();
		}
		return AuthenticationResponse.success(user, ROLES.get(user),
				Map.of("iss", issuer, "login", logins.incrementAndGet()));
	}

}
