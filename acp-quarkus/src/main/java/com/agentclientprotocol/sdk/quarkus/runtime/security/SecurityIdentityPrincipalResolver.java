/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime.security;

import java.security.Principal;

import com.agentclientprotocol.sdk.agent.support.invocation.AcpInvocationContext;
import com.agentclientprotocol.sdk.agent.support.invocation.AcpMethodParameter;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import io.quarkus.security.identity.SecurityIdentity;
import org.jspecify.annotations.Nullable;

/**
 * Supplies a handler's {@link Principal} parameter as Quarkus shows it: the principal of the
 * message's {@link SecurityIdentity} (a {@code JsonWebToken} for a JWT, for instance), as an
 * injected {@code Principal} would be. An identity without a security identity gives its own
 * principal; a message for no one gives null.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class SecurityIdentityPrincipalResolver implements ArgumentResolver {

	@Override
	public boolean supportsParameter(AcpMethodParameter parameter) {
		return parameter.getParameterType() == Principal.class;
	}

	@Override
	public @Nullable Object resolveArgument(AcpMethodParameter parameter, AcpInvocationContext context) {
		return context.getIdentity().map(SecurityIdentityPrincipalResolver::principalOf).orElse(null);
	}

	private static Principal principalOf(AcpIdentity identity) {
		return identity.nativeIdentity(SecurityIdentity.class)
			.map(SecurityIdentity::getPrincipal)
			.orElseGet(identity::principal);
	}

}
