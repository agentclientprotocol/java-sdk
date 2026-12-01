/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime.security;

import java.util.concurrent.CompletionException;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.quarkus.AcpSecurityIdentityMapper;
import io.quarkus.arc.ManagedContext;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;
import io.smallrye.mutiny.converters.uni.UniReactorConverters;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * Reads the signed-in user from Quarkus security when the application's client sends: the
 * {@link SecurityIdentity} of the sending request, from {@link CurrentIdentityAssociation} in that
 * request's CDI request context. It reads the concrete identity, never the request-scoped proxy an
 * injected {@code SecurityIdentity} is, so the identity stays the sender's after the request ends.
 * On a worker thread it reads the identity at once; on the event loop, where resolving a lazily
 * authenticated identity must not block, it takes the identity if it is already resolved, and for
 * a reactive call subscribes to {@link CurrentIdentityAssociation#getDeferredIdentity()}. A thread
 * without a request context, and an anonymous user, send as no one. The extension installs it on
 * the application's client when the application has Quarkus security.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class QuarkusIdentityCapture implements AcpIdentityCapture {

	private final CurrentIdentityAssociation association;

	private final ManagedContext requestContext;

	private final AcpSecurityIdentityMapper mapper;

	/**
	 * Creates a capture.
	 * @param association the association of the current request context (the container's
	 * request-scoped bean, called through its proxy)
	 * @param requestContext the container's request context
	 * @param mapper turns a security identity into an identity
	 */
	public QuarkusIdentityCapture(CurrentIdentityAssociation association, ManagedContext requestContext,
			AcpSecurityIdentityMapper mapper) {
		this.association = association;
		this.requestContext = requestContext;
		this.mapper = mapper;
	}

	@Override
	public @Nullable AcpIdentity capture() {
		if (!this.requestContext.isActive()) {
			return null;
		}
		SecurityIdentity identity = BlockingOperationControl.isBlockingAllowed() ? this.association.getIdentity()
				: resolvedOrNull();
		return (identity != null) ? this.mapper.toIdentity(identity) : null;
	}

	@Override
	public Mono<AcpIdentity> capture(ContextView context) {
		if (!this.requestContext.isActive() || BlockingOperationControl.isBlockingAllowed()) {
			return Mono.empty();
		}
		// The event loop: the identity may still be resolving (lazy authentication).
		return this.association.getDeferredIdentity()
			.convert()
			.with(UniReactorConverters.toMono())
			.mapNotNull(this.mapper::toIdentity);
	}

	/** The deferred identity when it has already resolved, without waiting for it. */
	private @Nullable SecurityIdentity resolvedOrNull() {
		try {
			return this.association.getDeferredIdentity().subscribeAsCompletionStage().getNow(null);
		}
		catch (CompletionException e) {
			// Authentication failed: the request is for no one.
			return null;
		}
	}

}
