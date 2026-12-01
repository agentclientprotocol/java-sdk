/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus;

import java.security.Principal;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import io.quarkus.security.identity.SecurityIdentity;
import org.jspecify.annotations.Nullable;

/**
 * Turns Quarkus's {@link SecurityIdentity} into the {@link AcpIdentity} the SDK carries beside each
 * message. The default ({@link #defaults()}) takes the principal's name as the subject, the roles as
 * the authorities, a JWT's {@code iss} claim as the issuer when the principal is a MicroProfile
 * {@code JsonWebToken} (none otherwise), and the security identity itself as the native object,
 * which the agent side restores into {@code CurrentIdentityAssociation} and injects. Declare a bean
 * of this type to set the issuer another way, for an application that accepts users from more than
 * one source: the SDK binds HTTP connections and sessions to issuer and subject.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@FunctionalInterface
public interface AcpSecurityIdentityMapper {

	/**
	 * Maps a security identity.
	 * @param identity the security identity
	 * @return the identity, or null when it is no signed-in user (anonymous)
	 */
	@Nullable AcpIdentity toIdentity(SecurityIdentity identity);

	/**
	 * The default mapping, as the class describes; an anonymous identity, or one whose principal
	 * has no name, maps to null.
	 * @return the mapper
	 */
	static AcpSecurityIdentityMapper defaults() {
		return identity -> {
			Principal principal = identity.getPrincipal();
			if (identity.isAnonymous() || principal == null) {
				return null;
			}
			String name = principal.getName();
			if (name == null || name.isBlank()) {
				return null;
			}
			return new AcpIdentity(name, JwtIssuers.issuerOf(principal), identity.getRoles(), identity);
		};
	}

}
