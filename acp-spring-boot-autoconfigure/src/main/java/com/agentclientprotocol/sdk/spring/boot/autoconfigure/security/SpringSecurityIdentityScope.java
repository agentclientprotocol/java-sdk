/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import reactor.util.context.Context;

/**
 * Puts the user a message is for into Spring Security while an agent handler runs: a new
 * {@link SecurityContext} on the configured {@link SecurityContextHolderStrategy} of the handler's
 * thread, restored to what the thread had when the handler returns (as Spring Security's
 * {@code DelegatingSecurityContextRunnable} does), and the {@link ReactiveSecurityContextHolder}
 * context for the {@code Mono}s the handler returns or blocks on. The handler, and the beans it
 * calls, read the user as Spring code always does, and method security ({@code @PreAuthorize}) on
 * the agent bean decides on it. A message for no one runs with an empty context.
 *
 * <p>The authentication is the identity's own {@code Authentication} when it has one (the in-process
 * client captured it, or the HTTP host's request carried it); an identity from elsewhere becomes an
 * authenticated token with its subject and authorities.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
public class SpringSecurityIdentityScope implements AcpIdentityScope {

	private final SecurityContextHolderStrategy strategy;

	/**
	 * Creates a scope.
	 * @param strategy the strategy the application's security context lives in
	 */
	public SpringSecurityIdentityScope(SecurityContextHolderStrategy strategy) {
		this.strategy = strategy;
	}

	@Override
	public Scope open(@Nullable AcpIdentity identity) {
		SecurityContext previous = this.strategy.getContext();
		SecurityContext context = this.strategy.createEmptyContext();
		context.setAuthentication(authenticationOf(identity));
		this.strategy.setContext(context);
		return () -> {
			if (this.strategy.createEmptyContext().equals(previous)) {
				this.strategy.clearContext();
			}
			else {
				this.strategy.setContext(previous);
			}
		};
	}

	@Override
	public Context contextWith(Context context, @Nullable AcpIdentity identity) {
		Authentication authentication = authenticationOf(identity);
		if (authentication == null) {
			return ReactiveSecurityContextHolder.clearContext().apply(context);
		}
		return context.putAll(ReactiveSecurityContextHolder.withAuthentication(authentication).readOnly());
	}

	/**
	 * The Spring authentication of an identity: its own, or an authenticated token built from its
	 * subject and authorities; null for no identity.
	 * @param identity the identity, or null
	 * @return the authentication, or null
	 */
	static @Nullable Authentication authenticationOf(@Nullable AcpIdentity identity) {
		if (identity == null) {
			return null;
		}
		return identity.nativeIdentity(Authentication.class)
			.orElseGet(() -> UsernamePasswordAuthenticationToken.authenticated(identity.principal(), null,
					identity.authorities().stream().map(SimpleGrantedAuthority::new).toList()));
	}

}
