/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.util.List;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import io.micronaut.security.authentication.Authentication;
import org.jspecify.annotations.Nullable;

/**
 * Turns micronaut-security's {@link Authentication} into the {@link AcpIdentity} the SDK carries
 * beside each message. The default ({@link #defaults()}) takes the authentication's name as the
 * subject, its roles as the authorities, its {@code iss} attribute (a token's issuer claim) as the
 * issuer when it has one, and the authentication itself as the native object, which the agent side
 * hands to the handlers and to {@code SecurityService}. Declare a bean of this type to map
 * differently, such as an issuer for an authentication provider whose authentications carry none:
 * the SDK binds HTTP connections and sessions to issuer and subject.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@FunctionalInterface
public interface AcpAuthenticationMapper {

	/** The attribute the default mapping reads the issuer from: a JWT's issuer claim. */
	String ISSUER_ATTRIBUTE = "iss";

	/**
	 * Maps an authentication.
	 * @param authentication the authentication
	 * @return the identity, or null when it is no signed-in user (a blank name)
	 */
	@Nullable AcpIdentity toIdentity(Authentication authentication);

	/**
	 * The default mapping, as the class describes; an authentication with a blank name maps to
	 * null.
	 * @return the mapper
	 */
	static AcpAuthenticationMapper defaults() {
		return authentication -> {
			String name = authentication.getName();
			if (name == null || name.isBlank()) {
				return null;
			}
			Object issuer = authentication.getAttributes().get(ISSUER_ATTRIBUTE);
			List<String> roles = authentication.getRoles().stream().filter(role -> role != null).toList();
			return new AcpIdentity(name, (issuer != null) ? issuer.toString() : null, roles, authentication);
		};
	}

}
