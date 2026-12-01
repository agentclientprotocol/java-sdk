/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.security.Principal;

import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.agent.support.resolver.NativeIdentityResolver;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.integration.AcpClientCustomizer;
import com.agentclientprotocol.sdk.integration.AcpIdentityMapper;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.utils.SecurityService;
import jakarta.inject.Singleton;

/**
 * Connects micronaut-security to ACP when it is on the classpath, so the user an application
 * request was authenticated as reaches the {@code @AcpAgent}'s handlers:
 * <ul>
 * <li>in process, the application's client captures the user of the sending request
 * ({@link MicronautSecurityIdentityCapture}) for every call, and an {@code AcpReply} completed in a
 * request is answered by that request's user;</li>
 * <li>over HTTP on Micronaut's server, each request's {@link Authentication} is the identity of the
 * message it delivers ({@link AcpIdentityMapper}), and a connection is bound to its user by issuer
 * and subject;</li>
 * <li>on the agent side, each handler runs with the message's user in the {@code PropagatedContext}
 * ({@link MicronautSecurityIdentityScope}), where the application's {@code SecurityService}
 * ({@link AcpSecurityService}) finds it, and a handler method takes an {@code Authentication}
 * parameter.</li>
 * </ul>
 * The mapper, the capture, the scope and the identity mapper are {@code @Secondary}: a bean of the
 * application's of the same type is used instead. Without micronaut-security none of these beans
 * exists, and the agent sees the plain principal of an HTTP request, as before.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@Factory
@Requires(classes = { SecurityService.class, ServerRequestContext.class })
public class AcpSecurityBeans {

	/**
	 * The default mapping of an authentication to an identity.
	 * @return {@link AcpAuthenticationMapper#defaults()}
	 */
	@Singleton
	@Secondary
	public AcpAuthenticationMapper acpAuthenticationMapper() {
		return AcpAuthenticationMapper.defaults();
	}

	/**
	 * Reads the sending request's user when the in-process client sends.
	 * @param securityService the application's security service
	 * @param mapper the mapping to an identity
	 * @return the capture
	 */
	@Singleton
	@Secondary
	public AcpIdentityCapture acpIdentityCapture(SecurityService securityService, AcpAuthenticationMapper mapper) {
		return new MicronautSecurityIdentityCapture(securityService, mapper);
	}

	/**
	 * Puts each message's user into the handler thread's {@code PropagatedContext}.
	 * @return the scope
	 */
	@Singleton
	@Secondary
	public AcpIdentityScope acpIdentityScope() {
		return new MicronautSecurityIdentityScope();
	}

	/**
	 * Installs the capture on the application's client.
	 * @param capture the capture
	 * @return the customizer
	 */
	@Singleton
	public AcpClientCustomizer acpIdentityCaptureCustomizer(AcpIdentityCapture capture) {
		return spec -> spec.identityCapture(capture);
	}

	/**
	 * Maps an HTTP request's principal, the {@code Authentication} micronaut-security put on the
	 * request, to the identity of the message the request delivers; another principal by its name.
	 * @param mapper the mapping of an authentication
	 * @return the identity mapper
	 */
	@Singleton
	@Secondary
	public AcpIdentityMapper acpIdentityMapper(AcpAuthenticationMapper mapper) {
		return (Principal principal) -> (principal instanceof Authentication authentication)
				? mapper.toIdentity(authentication) : AcpIdentity.of(principal);
	}

	/**
	 * Supplies a handler method's {@code Authentication} parameter (or one of a subtype).
	 * @return the resolver
	 */
	@Singleton
	public ArgumentResolver acpAuthenticationResolver() {
		return new NativeIdentityResolver(Authentication.class);
	}

}
