/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.util.List;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.integration.AcpIdentityMapper;
import io.micrometer.context.ContextRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Spring Security adapter's pieces: the mapping of an {@code Authentication}, the capture from
 * the thread and from the Reactor context, and the scope that puts a user into the security context,
 * clears what another thread propagated, and restores what was there.
 */
class SpringSecurityIdentityTests {

	private final SecurityContextHolderStrategy strategy = SecurityContextHolder.getContextHolderStrategy();

	private static final Authentication BOB = UsernamePasswordAuthenticationToken.authenticated("bob", null,
			AuthorityUtils.createAuthorityList("ROLE_ADJUSTER"));

	@AfterEach
	void clear() {
		strategy.clearContext();
	}

	@Test
	void anAuthenticationMapsToItsNameAuthoritiesAndItself() {
		AcpIdentity bob = AcpAuthenticationMapper.defaults().toIdentity(BOB);

		assertThat(bob.subject()).isEqualTo("bob");
		assertThat(bob.issuer()).isNull();
		assertThat(bob.authorities()).containsExactly("ROLE_ADJUSTER");
		assertThat(bob.nativeIdentity()).isSameAs(BOB);
		assertThat(AcpAuthenticationMapper.defaults()
			.toIdentity(new AnonymousAuthenticationToken("key", "anonymous",
					AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))))
			.isNull();
		assertThat(AcpAuthenticationMapper.defaults()
			.toIdentity(UsernamePasswordAuthenticationToken.unauthenticated("bob", "secret"))).isNull();
	}

	@Test
	void theCaptureReadsTheThreadAndTheReactorContext() {
		SpringSecurityIdentityCapture capture = new SpringSecurityIdentityCapture(strategy,
				AcpAuthenticationMapper.defaults());

		assertThat(capture.capture()).isNull();
		SecurityContext context = strategy.createEmptyContext();
		context.setAuthentication(BOB);
		strategy.setContext(context);
		assertThat(capture.capture()).isEqualTo(AcpIdentity.of("bob"));

		assertThat(capture.capture(Context.empty()).block()).isNull();
		assertThat(capture.capture(ReactiveSecurityContextHolder.withAuthentication(BOB)).block())
			.isEqualTo(AcpIdentity.of("bob"));
	}

	@Test
	void theScopeHoldsTheUserForTheCallAndRestoresThePreviousContext() {
		SpringSecurityIdentityScope scope = new SpringSecurityIdentityScope(strategy);
		AcpIdentity bob = AcpAuthenticationMapper.defaults().toIdentity(BOB);

		try (AcpIdentityScope.Scope ignored = scope.open(bob)) {
			assertThat(strategy.getContext().getAuthentication()).isSameAs(BOB);
		}
		assertThat(strategy.getContext().getAuthentication()).isNull();

		SecurityContext previous = strategy.createEmptyContext();
		Authentication carol = UsernamePasswordAuthenticationToken.authenticated("carol", null, List.of());
		previous.setAuthentication(carol);
		strategy.setContext(previous);
		try (AcpIdentityScope.Scope ignored = scope.open(null)) {
			assertThat(strategy.getContext().getAuthentication()).as("nobody").isNull();
		}
		assertThat(strategy.getContext().getAuthentication()).isSameAs(carol);
	}

	/**
	 * A handler thread that an executor gave the submitting request's propagated state (its
	 * security context, and whatever else the application registered for propagation) runs the
	 * message with none of it, as the message's user only, and gets exactly that state back when the
	 * scope closes.
	 */
	@Test
	void propagatedThreadStateIsClearedForTheCallAndRestored() {
		ThreadLocal<String> request = new ThreadLocal<>();
		ContextRegistry.getInstance().registerThreadLocalAccessor("desk.request", request);
		try {
			SpringSecurityIdentityScope scope = new SpringSecurityIdentityScope(strategy);
			SecurityContext carols = strategy.createEmptyContext();
			carols.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("carol", null, List.of()));
			strategy.setContext(carols);
			request.set("carol's request");

			try (AcpIdentityScope.Scope ignored = scope.open(AcpAuthenticationMapper.defaults().toIdentity(BOB))) {
				assertThat(strategy.getContext().getAuthentication()).isSameAs(BOB);
				assertThat(request.get()).isNull();
			}
			assertThat(strategy.getContext()).isSameAs(carols);
			assertThat(request.get()).isEqualTo("carol's request");
		}
		finally {
			ContextRegistry.getInstance().removeThreadLocalAccessor("desk.request");
			request.remove();
		}
	}

	@Test
	void anIdentityFromElsewhereBecomesAnAuthenticatedToken() {
		Authentication built = SpringSecurityIdentityScope
			.authenticationOf(new AcpIdentity("dave", null, List.of("ROLE_CLERK"), null));

		assertThat(built.getName()).isEqualTo("dave");
		assertThat(built.isAuthenticated()).isTrue();
		assertThat(AuthorityUtils.authorityListToSet(built.getAuthorities())).containsExactly("ROLE_CLERK");
		assertThat(SpringSecurityIdentityScope.authenticationOf(null)).isNull();
	}

	@Test
	void theReactiveContextCarriesTheUserOrNone() {
		SpringSecurityIdentityScope scope = new SpringSecurityIdentityScope(strategy);
		AcpIdentity bob = AcpAuthenticationMapper.defaults().toIdentity(BOB);

		Mono<String> name = ReactiveSecurityContextHolder.getContext()
			.map(context -> context.getAuthentication().getName())
			.defaultIfEmpty("nobody");

		assertThat(name.contextWrite(context -> scope.contextWith(context, bob)).block()).isEqualTo("bob");
		assertThat(name.contextWrite(context -> scope.contextWith(context, null))
			.contextWrite(ReactiveSecurityContextHolder.withAuthentication(BOB))
			.block()).isEqualTo("nobody");
	}

	@Test
	void theAutoConfigurationInstallsTheAdapterAndMapsHttpPrincipals() {
		new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(AcpSecurityAutoConfiguration.class))
			.run(context -> {
				assertThat(context).hasSingleBean(SpringSecurityIdentityCapture.class)
					.hasSingleBean(SpringSecurityIdentityScope.class);
				AcpIdentityMapper mapper = context.getBean(AcpIdentityMapper.class);
				assertThat(mapper.identityOf(BOB).authorities()).containsExactly("ROLE_ADJUSTER");
				assertThat(mapper.identityOf(() -> "plain")).isEqualTo(AcpIdentity.of("plain"));
			});
	}

}
