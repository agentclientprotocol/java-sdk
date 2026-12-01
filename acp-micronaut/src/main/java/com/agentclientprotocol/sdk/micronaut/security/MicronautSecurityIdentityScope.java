/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import reactor.util.context.Context;

/**
 * Puts the user a message is for into Micronaut's {@link PropagatedContext} while an agent handler
 * runs, and takes it out after: the handler's thread gets the thread's current context plus the
 * user, propagated until the handler returns, and the scope's close restores what the thread had.
 * The application's {@code SecurityService} ({@link AcpSecurityService}) reads the user from there,
 * so handler code, and the beans it calls, see the user as Micronaut code always does. A message
 * for no one runs with no user, never with whatever a pooled thread was left with. The
 * {@code Mono}s a handler returns or blocks on carry the same element in the
 * {@code PropagatedContext} of their Reactor context ({@link ReactorPropagation}).
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class MicronautSecurityIdentityScope implements AcpIdentityScope {

	@Override
	public Scope open(@Nullable AcpIdentity identity) {
		PropagatedContext.Scope scope = AcpPropagatedIdentity.of(identity)
			.into(PropagatedContext.getOrEmpty())
			.propagate();
		return scope::close;
	}

	@Override
	public Context contextWith(Context context, @Nullable AcpIdentity identity) {
		PropagatedContext propagated = ReactorPropagation.findPropagatedContext(context)
			.orElseGet(PropagatedContext::empty);
		return ReactorPropagation.addPropagatedContext(context, AcpPropagatedIdentity.of(identity).into(propagated));
	}

}
