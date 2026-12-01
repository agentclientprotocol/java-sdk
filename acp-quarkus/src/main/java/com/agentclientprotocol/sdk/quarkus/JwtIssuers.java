/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus;

import java.security.Principal;

import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jspecify.annotations.Nullable;

/**
 * The issuer of a principal that is a MicroProfile {@link JsonWebToken}. The JWT API is an optional
 * dependency: {@link #issuerOf} looks for it once, and touches the token type only when it is there.
 */
final class JwtIssuers {

	private static final boolean JWT_PRESENT = isPresent("org.eclipse.microprofile.jwt.JsonWebToken");

	private JwtIssuers() {
	}

	/**
	 * Returns a JWT principal's {@code iss} claim.
	 * @param principal the principal
	 * @return the issuer, or null when the principal is no JWT or the token names none
	 */
	static @Nullable String issuerOf(Principal principal) {
		return JWT_PRESENT ? Jwt.issuerOf(principal) : null;
	}

	static boolean isPresent(String className) {
		try {
			Class.forName(className, false, JwtIssuers.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException | LinkageError e) {
			return false;
		}
	}

	/** Loaded only when the JWT API is on the classpath. */
	private static final class Jwt {

		static @Nullable String issuerOf(Principal principal) {
			if (principal instanceof JsonWebToken token) {
				String issuer = token.getIssuer();
				return (issuer == null || issuer.isBlank()) ? null : issuer;
			}
			return null;
		}

	}

}
