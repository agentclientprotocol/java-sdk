/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.support.resolver;

import java.security.Principal;

import com.agentclientprotocol.sdk.agent.support.invocation.AcpInvocationContext;
import com.agentclientprotocol.sdk.agent.support.invocation.AcpMethodParameter;
import org.jspecify.annotations.Nullable;

/**
 * Supplies a {@link Principal} parameter: the user the host authenticated for the connection the
 * request or notification arrived on ({@link AcpInvocationContext#getPrincipal()}). Over HTTP it is
 * the principal of the request that opened the connection, as the host's security (Spring Security,
 * Quarkus security, a servlet container) authenticated it; the endpoint refuses a later request on
 * that connection from another user with 403, so every call on a connection has the same one. It is
 * one of the built-in {@link ArgumentResolver}s that
 * {@link com.agentclientprotocol.sdk.agent.support.AcpAgentSupport AcpAgentSupport} registers by
 * default, so an application never creates or registers it: it declares the parameter.
 *
 * <p>Any handler method can take one, extension methods included. The parameter's type must be
 * exactly {@code java.security.Principal}. It is {@code null} over stdio, in process, and on a
 * connection opened without authentication; {@link #resolveArgument} never throws.
 *
 * <p>It is a separate value from the per-request {@link com.agentclientprotocol.sdk.spec.AcpCaller}
 * ({@link AcpCallerResolver}), which the client declares; the SDK does not reconcile the two. An
 * application that lets one authenticated client act for several people checks the caller against
 * the principal itself.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class PrincipalResolver implements ArgumentResolver {

	@Override
	public boolean supportsParameter(AcpMethodParameter parameter) {
		return parameter.getParameterType() == Principal.class;
	}

	@Override
	public @Nullable Object resolveArgument(AcpMethodParameter parameter, AcpInvocationContext context) {
		return context.getPrincipal().orElse(null);
	}

}
