/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.utils.SecurityService;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * Reads the signed-in user from micronaut-security when the in-process client sends: from the
 * application's {@link SecurityService} on the sending thread (a controller running for a
 * request, on the event loop or on an executor Micronaut propagated the request to), and from the
 * request in a reactive call's Reactor context ({@code ServerRequestContext.currentRequest(ctx)}),
 * as a reactive controller's chain carries it. The module installs it on the application's client
 * when micronaut-security is on the classpath.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class MicronautSecurityIdentityCapture implements AcpIdentityCapture {

	private final SecurityService securityService;

	private final AcpAuthenticationMapper mapper;

	/**
	 * Creates a capture.
	 * @param securityService the application's security service
	 * @param mapper turns an authentication into an identity
	 */
	public MicronautSecurityIdentityCapture(SecurityService securityService, AcpAuthenticationMapper mapper) {
		this.securityService = securityService;
		this.mapper = mapper;
	}

	@Override
	public @Nullable AcpIdentity capture() {
		Authentication authentication = securityService.getAuthentication().orElse(null);
		return (authentication != null) ? mapper.toIdentity(authentication) : null;
	}

	@Override
	public Mono<AcpIdentity> capture(ContextView context) {
		return Mono.justOrEmpty(ServerRequestContext.currentRequest(context))
			.flatMap(request -> Mono.justOrEmpty(request.getUserPrincipal(Authentication.class)))
			.mapNotNull(mapper::toIdentity);
	}

}
