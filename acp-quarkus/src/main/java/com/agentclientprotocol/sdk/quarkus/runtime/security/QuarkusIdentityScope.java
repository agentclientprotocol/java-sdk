/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import io.quarkus.arc.InjectableContext;
import io.quarkus.arc.ManagedContext;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import org.jspecify.annotations.Nullable;

/**
 * Puts the user a message is for into Quarkus security while an agent handler runs: the handler
 * runs in a CDI request context of its own, whose {@link CurrentIdentityAssociation} holds the
 * message's {@link SecurityIdentity}. The handler, and the beans it calls, read the user as Quarkus
 * code always does (an injected {@code SecurityIdentity}, {@code CurrentIdentityAssociation}), and
 * {@code @RolesAllowed} on the agent bean decides on it. A message for no one runs as the anonymous
 * user.
 *
 * <p>The request context is always a new one, also when the handler's thread already has one: the
 * worker pool propagates the request context of the thread that submitted the handler, which is not
 * necessarily the request of the message's user (another sender's thread may deliver it), and its
 * identity must not be changed. On close the new context is terminated and the thread's previous
 * one, if any, is active again, untouched.
 *
 * <p>The security identity is the identity's own when it has one (the in-process client captured it,
 * or the HTTP host's request carried it); an identity from elsewhere becomes a security identity with
 * its subject and authorities as roles.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class QuarkusIdentityScope implements AcpIdentityScope {

	private final CurrentIdentityAssociation association;

	private final ManagedContext requestContext;

	/**
	 * Creates a scope.
	 * @param association the association of the current request context (the container's
	 * request-scoped bean, called through its proxy)
	 * @param requestContext the container's request context
	 */
	public QuarkusIdentityScope(CurrentIdentityAssociation association, ManagedContext requestContext) {
		this.association = association;
		this.requestContext = requestContext;
	}

	@Override
	public Scope open(@Nullable AcpIdentity identity) {
		InjectableContext.ContextState outer = this.requestContext.isActive() ? this.requestContext.getState() : null;
		this.requestContext.activate();
		Scope scope = () -> {
			this.requestContext.terminate();
			if (outer != null) {
				this.requestContext.activate(outer);
			}
		};
		SecurityIdentity user = securityIdentityOf(identity);
		if (user != null) {
			try {
				this.association.setIdentity(user);
			}
			catch (RuntimeException e) {
				scope.close();
				throw e;
			}
		}
		return scope;
	}

	/**
	 * The Quarkus security identity of an identity: its own, or one built from its subject and
	 * authorities; null for no identity.
	 * @param identity the identity, or null
	 * @return the security identity, or null
	 */
	static @Nullable SecurityIdentity securityIdentityOf(@Nullable AcpIdentity identity) {
		if (identity == null) {
			return null;
		}
		return identity.nativeIdentity(SecurityIdentity.class)
			.orElseGet(() -> QuarkusSecurityIdentity.builder()
				.setPrincipal(new QuarkusPrincipal(identity.subject()))
				.addRoles(identity.authorities())
				.build());
	}

}
