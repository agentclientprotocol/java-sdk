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
 * runs, and takes it out after. The handler runs in a context of its own, holding the user and
 * nothing else, propagated until the handler returns; closing the scope restores exactly the
 * context the thread had. The thread's own context is never extended: in process, the thread that
 * hands a message to the handler may carry the propagated context of another user's request (its
 * {@code HttpRequest} among it), which must not reach this message's handler. The application's
 * {@code SecurityService} ({@link AcpSecurityService}) reads the user from there, so handler code,
 * and the beans it calls, see the user as Micronaut code always does, and
 * {@code ServerRequestContext.currentRequest()} is empty in a handler. A message for no one runs
 * with no user. The {@code Mono}s a handler returns or blocks on carry the same context in their
 * Reactor context ({@link ReactorPropagation}), in place of any they had.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class MicronautSecurityIdentityScope implements AcpIdentityScope {

	@Override
	public Scope open(@Nullable AcpIdentity identity) {
		PropagatedContext.Scope scope = PropagatedContext.empty().plus(AcpPropagatedIdentity.of(identity)).propagate();
		return scope::close;
	}

	@Override
	public Context contextWith(Context context, @Nullable AcpIdentity identity) {
		return ReactorPropagation.addPropagatedContext(context,
				PropagatedContext.empty().plus(AcpPropagatedIdentity.of(identity)));
	}

}
