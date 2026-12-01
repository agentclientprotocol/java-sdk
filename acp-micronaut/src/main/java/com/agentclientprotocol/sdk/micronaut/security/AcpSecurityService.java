/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.token.RolesFinder;
import io.micronaut.security.utils.DefaultSecurityService;
import io.micronaut.security.utils.SecurityService;
import jakarta.inject.Singleton;

/**
 * The application's {@link SecurityService}, which also knows the user an ACP message is for:
 * inside an {@code @AcpAgent}'s handler it answers with the message's user, and everywhere else as
 * micronaut-security's {@link DefaultSecurityService}, which it replaces, does, from the current
 * HTTP request. Micronaut's own service finds no user in a handler: the handler runs on the agent's
 * thread, outside any request, and the user may have come in process from another request or over
 * the in-memory transport. With this one, agent code reads the user as Micronaut code always does:
 *
 * <pre>{@code
 * @Prompt
 * PromptResponse prompt(PromptRequest request) {
 *     String user = securityService.username().orElseThrow();   // the turn's user
 *     ...
 * }
 * }</pre>
 *
 * <p>In order, the user is: the one an agent handler runs for, which
 * {@link MicronautSecurityIdentityScope} put into the handler thread's {@code PropagatedContext} (no
 * one, for a message without a user); else the one the thread runs for through
 * {@link AcpIdentityContext#callAs}; else the user of the current HTTP request. Roles are checked
 * with the application's {@link RolesFinder}, as Micronaut's service does.
 *
 * <p>An application that has its own {@code SecurityService} replaces this one
 * ({@code @Replaces(AcpSecurityService.class)}), and reads the handler's user from
 * {@link AcpIdentityContext#current()}.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@Singleton
@Replaces(DefaultSecurityService.class)
@Requires(classes = { SecurityService.class, ServerRequestContext.class })
public class AcpSecurityService implements SecurityService {

	private final RolesFinder rolesFinder;

	/**
	 * Creates the service.
	 * @param rolesFinder checks roles, as Micronaut's own service does
	 */
	public AcpSecurityService(RolesFinder rolesFinder) {
		this.rolesFinder = rolesFinder;
	}

	@Override
	public Optional<String> username() {
		return getAuthentication().map(Principal::getName);
	}

	@Override
	public Optional<Authentication> getAuthentication() {
		AcpPropagatedIdentity handler = AcpPropagatedIdentity.current();
		if (handler != null) {
			return Optional.ofNullable(handler.authentication());
		}
		AcpIdentity onThread = AcpIdentityContext.current();
		if (onThread != null) {
			return Optional.ofNullable(AcpPropagatedIdentity.authenticationOf(onThread));
		}
		return ServerRequestContext.currentRequest().flatMap(AcpSecurityService::authenticationOf);
	}

	@Override
	public boolean isAuthenticated() {
		return getAuthentication().isPresent();
	}

	@Override
	public boolean hasRole(String role) {
		return getAuthentication()
			.map(authentication -> rolesFinder.hasAnyRequiredRoles(List.of(role), authentication.getRoles()))
			.orElse(false);
	}

	private static Optional<Authentication> authenticationOf(HttpRequest<Object> request) {
		return request.getUserPrincipal(Authentication.class);
	}

}
