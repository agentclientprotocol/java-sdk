/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.security.authentication.Authentication;
import org.jspecify.annotations.Nullable;

/**
 * The user an agent handler runs for, in Micronaut's {@link PropagatedContext}: present for the
 * length of the handler, with no authentication when the message is for no one. Its presence tells
 * {@link AcpSecurityService} that the thread serves an ACP message, so the thread's HTTP request, if
 * any were left on it, never speaks for the handler.
 *
 * @param authentication the user's authentication, or null for no one
 */
record AcpPropagatedIdentity(@Nullable Authentication authentication) implements PropagatedContextElement {

	/**
	 * The element of an identity: its own {@code Authentication} when it has one (the in-process
	 * client captured it, or the HTTP request carried it), otherwise one built from its subject,
	 * authorities as roles, and issuer as the {@code iss} attribute.
	 * @param identity the identity, or null for no one
	 * @return the element
	 */
	static AcpPropagatedIdentity of(@Nullable AcpIdentity identity) {
		return new AcpPropagatedIdentity(authenticationOf(identity));
	}

	/**
	 * The authentication of an identity, as {@link #of} describes.
	 * @param identity the identity, or null
	 * @return the authentication, or null for no identity
	 */
	static @Nullable Authentication authenticationOf(@Nullable AcpIdentity identity) {
		if (identity == null) {
			return null;
		}
		return identity.nativeIdentity(Authentication.class).orElseGet(() -> {
			String issuer = identity.issuer();
			return (issuer != null)
					? Authentication.build(identity.subject(), identity.authorities(),
							java.util.Map.of(AcpAuthenticationMapper.ISSUER_ATTRIBUTE, issuer))
					: Authentication.build(identity.subject(), identity.authorities());
		});
	}

	/**
	 * {@code context} with this element in place of one it holds already.
	 * @param context the context
	 * @return the new context
	 */
	PropagatedContext into(PropagatedContext context) {
		return context.find(AcpPropagatedIdentity.class)
			.map(previous -> context.replace(previous, this))
			.orElseGet(() -> context.plus(this));
	}

	/**
	 * The element on this thread, while an agent handler runs on it.
	 * @return the element, or null outside a handler
	 */
	static @Nullable AcpPropagatedIdentity current() {
		return PropagatedContext.find().flatMap(context -> context.find(AcpPropagatedIdentity.class)).orElse(null);
	}

}
