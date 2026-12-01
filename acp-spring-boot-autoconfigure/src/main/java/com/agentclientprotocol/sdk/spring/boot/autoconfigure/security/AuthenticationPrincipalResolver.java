/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import com.agentclientprotocol.sdk.agent.support.invocation.AcpInvocationContext;
import com.agentclientprotocol.sdk.agent.support.invocation.AcpMethodParameter;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

/**
 * Supplies a handler method parameter annotated {@link AuthenticationPrincipal} with
 * {@code Authentication.getPrincipal()} of the user the message is for, as Spring MVC does for a
 * controller: a {@code UserDetails}, a {@code Jwt}, or the application's own principal type. The
 * value is null when there is no user, or the principal is not of the parameter's type (Spring's
 * {@code errorOnInvalidType} is not supported: it is always null then). SpEL
 * {@code expression}s are not supported.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class AuthenticationPrincipalResolver implements ArgumentResolver {

	@Override
	public boolean supportsParameter(AcpMethodParameter parameter) {
		return parameter.hasAnnotation(AuthenticationPrincipal.class);
	}

	@Override
	public @Nullable Object resolveArgument(AcpMethodParameter parameter, AcpInvocationContext context) {
		Object principal = context.getIdentity()
			.flatMap(identity -> identity.nativeIdentity(Authentication.class))
			.map(Authentication::getPrincipal)
			.orElse(null);
		return parameter.getParameterType().isInstance(principal) ? principal : null;
	}

}
