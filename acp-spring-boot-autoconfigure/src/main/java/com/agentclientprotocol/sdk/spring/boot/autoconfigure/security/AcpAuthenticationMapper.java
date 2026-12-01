/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.util.List;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/**
 * Turns Spring Security's {@link Authentication} into the {@link AcpIdentity} the SDK carries
 * beside each message. The default ({@link #defaults()}) takes the authentication's name as the
 * subject, its granted authorities as the authorities, no issuer, and the authentication itself as
 * the native object, which the agent side restores into the {@code SecurityContextHolder} and
 * injects. Declare a bean of this type to set the issuer, for an application that accepts tokens
 * of more than one issuer: the SDK binds HTTP connections and sessions to issuer and subject.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@FunctionalInterface
public interface AcpAuthenticationMapper {

	/**
	 * Maps an authentication.
	 * @param authentication the authentication
	 * @return the identity, or null when it is no signed-in user (anonymous or not authenticated)
	 */
	@Nullable AcpIdentity toIdentity(Authentication authentication);

	/**
	 * The default mapping, as the class describes; anonymous and unauthenticated authentications
	 * map to null.
	 * @return the mapper
	 */
	static AcpAuthenticationMapper defaults() {
		return authentication -> {
			if (!authentication.isAuthenticated() || authentication instanceof AnonymousAuthenticationToken) {
				return null;
			}
			String name = authentication.getName();
			if (name == null || name.isBlank()) {
				return null;
			}
			List<String> authorities = authentication.getAuthorities()
				.stream()
				.map(GrantedAuthority::getAuthority)
				.filter(authority -> authority != null)
				.toList();
			return new AcpIdentity(name, null, authorities, authentication);
		};
	}

}
