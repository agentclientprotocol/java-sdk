/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.integration;

import java.security.Principal;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import org.jspecify.annotations.Nullable;

/**
 * Maps the principal a framework's security authenticated for an HTTP request to the
 * {@link AcpIdentity} the request's message is handled with: the framework's own object, with its
 * authorities and issuer. A framework integration provides one when the framework's security is
 * present and hands it to {@link AcpListeners#endpoint(AcpAgentSettings,
 * com.agentclientprotocol.sdk.agent.AcpAgentFactory, AcpIdentityMapper)}; without one the endpoint
 * uses {@link AcpIdentity#of(Principal)}, the principal's name.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@FunctionalInterface
public interface AcpIdentityMapper {

	/**
	 * Maps a request's principal.
	 * @param principal the principal the host authenticated
	 * @return the identity, or null when the principal is no signed-in user (an anonymous one)
	 */
	@Nullable AcpIdentity identityOf(Principal principal);

}
