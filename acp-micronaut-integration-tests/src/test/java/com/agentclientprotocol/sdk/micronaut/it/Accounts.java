/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.authentication.AuthenticationRequest;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/** The secured test's one account, alice, signing in with HTTP basic authentication. */
@Singleton
@Requires(env = "secured")
class Accounts<B> implements HttpRequestAuthenticationProvider<B> {

	static final String USER = "alice";

	static final String PASSWORD = "wonderland";

	@Override
	public AuthenticationResponse authenticate(@Nullable HttpRequest<B> request,
			AuthenticationRequest<String, String> authRequest) {
		boolean alice = USER.equals(authRequest.getIdentity()) && PASSWORD.equals(authRequest.getSecret());
		return alice ? AuthenticationResponse.success(USER) : AuthenticationResponse.failure();
	}

}
