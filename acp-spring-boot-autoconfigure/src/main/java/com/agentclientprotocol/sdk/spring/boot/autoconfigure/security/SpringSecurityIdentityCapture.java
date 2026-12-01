/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

/**
 * Reads the signed-in user from Spring Security when the in-process client sends: from the
 * configured {@link SecurityContextHolderStrategy} on the sending thread (a servlet request's
 * thread), and from {@link ReactiveSecurityContextHolder} in a reactive call's Reactor context (a
 * WebFlux request's chain). The autoconfiguration installs it on the application's client when
 * Spring Security is on the classpath.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class SpringSecurityIdentityCapture implements AcpIdentityCapture {

	private final SecurityContextHolderStrategy strategy;

	private final AcpAuthenticationMapper mapper;

	/**
	 * Creates a capture.
	 * @param strategy the strategy the application's security context lives in
	 * @param mapper turns an authentication into an identity
	 */
	public SpringSecurityIdentityCapture(SecurityContextHolderStrategy strategy, AcpAuthenticationMapper mapper) {
		this.strategy = strategy;
		this.mapper = mapper;
	}

	@Override
	public @Nullable AcpIdentity capture() {
		Authentication authentication = this.strategy.getContext().getAuthentication();
		return (authentication != null) ? this.mapper.toIdentity(authentication) : null;
	}

	@Override
	public Mono<AcpIdentity> capture(ContextView context) {
		return ReactiveSecurityContextHolder.getContext()
			.mapNotNull(SecurityContext::getAuthentication)
			.mapNotNull(this.mapper::toIdentity)
			.contextWrite(Context.of(context));
	}

}
