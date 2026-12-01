/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.context.ServerHttpRequestContext;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The pieces of the micronaut-security adapter on their own: the mapping to an identity, the
 * scope that puts a handler's user into the {@code PropagatedContext}, the {@code SecurityService}
 * bridge that reads it there before the request, and the capture of the sending request's user.
 */
class MicronautSecurityAdapterTest {

	private static final Authentication BOB = Authentication.build("bob", List.of("ADJUSTER"),
			Map.of("iss", "https://desk"));

	private static final Authentication ALICE = Authentication.build("alice", List.of("SUPERVISOR"));

	private final AcpSecurityService security = new AcpSecurityService(attributes -> List.of());

	private final AcpIdentityScope scope = new MicronautSecurityIdentityScope();

	private final AcpAuthenticationMapper mapper = AcpAuthenticationMapper.defaults();

	@Test
	void theDefaultMappingTakesNameRolesIssuerAndTheAuthenticationItself() {
		AcpIdentity bob = mapper.toIdentity(BOB);

		assertThat(bob).isNotNull();
		assertThat(bob.subject()).isEqualTo("bob");
		assertThat(bob.issuer()).isEqualTo("https://desk");
		assertThat(bob.authorities()).containsExactly("ADJUSTER");
		assertThat(bob.nativeIdentity()).isSameAs(BOB);
		assertThat(mapper.toIdentity(ALICE)).extracting(AcpIdentity::issuer).isNull();
		assertThat(mapper.toIdentity(named(" "))).isNull();
		assertThat(mapper.toIdentity(named(null))).isNull();
	}

	@Test
	void anIdentityWithoutAnAuthenticationGetsOneBuiltFromItsSubjectAuthoritiesAndIssuer() {
		Authentication built = AcpPropagatedIdentity
			.authenticationOf(new AcpIdentity("carol", "https://other", Set.of("ADJUSTER"), null));

		assertThat(built).isNotNull();
		assertThat(built.getName()).isEqualTo("carol");
		assertThat(built.getRoles()).containsExactly("ADJUSTER");
		assertThat(built.getAttributes()).containsEntry("iss", "https://other");
		assertThat(AcpPropagatedIdentity.authenticationOf(AcpIdentity.of("dave")).getAttributes()).isEmpty();
		assertThat(AcpPropagatedIdentity.authenticationOf(null)).isNull();
	}

	@Test
	void outsideAHandlerTheServiceReadsTheRequestsUser() {
		assertThat(security.getAuthentication()).isEmpty();
		assertThat(security.isAuthenticated()).isFalse();
		assertThat(security.hasRole("ADJUSTER")).isFalse();

		ServerRequestContext.with(request(BOB), () -> {
			assertThat(security.username()).contains("bob");
			assertThat(security.isAuthenticated()).isTrue();
			assertThat(security.hasRole("ADJUSTER")).isTrue();
			assertThat(security.hasRole("SUPERVISOR")).isFalse();
		});
		ServerRequestContext.with(request(() -> "plain"), (Runnable) () -> assertThat(security.getAuthentication()).isEmpty());
		ServerRequestContext.with(request(null), (Runnable) () -> assertThat(security.getAuthentication()).isEmpty());
	}

	@Test
	void aHandlersUserWinsOverTheRequestsAndIsGoneWhenTheScopeCloses() {
		ServerRequestContext.with(request(ALICE), () -> {
			try (AcpIdentityScope.Scope handler = scope.open(mapper.toIdentity(BOB))) {
				assertThat(security.getAuthentication()).containsSame(BOB);
				try (AcpIdentityScope.Scope noOne = scope.open(null)) {
					// A message for no one: not the request's user, nor the outer handler's.
					assertThat(security.getAuthentication()).isEmpty();
				}
				assertThat(security.username()).contains("bob");
			}
			assertThat(security.username()).contains("alice");
		});
		assertThat(PropagatedContext.find()).isEmpty();
		assertThat(security.getAuthentication()).isEmpty();
	}

	/**
	 * A handler thread that inherited another request's propagated context (its request, and even
	 * another handler's user) runs the message as the message's user, in a context of its own that
	 * holds nothing of the inherited one, gets exactly the inherited context back when the scope
	 * closes, and keeps nothing of the message for the next one.
	 */
	@Test
	void anInheritedPropagatedContextIsShadowedAndRestoredExactly() {
		PropagatedContext inherited = PropagatedContext.empty()
			.plus(new ServerHttpRequestContext(request(ALICE)))
			.plus(AcpPropagatedIdentity.of(mapper.toIdentity(ALICE)));
		try (PropagatedContext.Scope thread = inherited.propagate()) {
			assertThat(security.username()).contains("alice");

			try (AcpIdentityScope.Scope bobs = scope.open(mapper.toIdentity(BOB))) {
				assertThat(security.getAuthentication()).containsSame(BOB);
				assertThat(ServerRequestContext.currentRequest()).isEmpty();
				assertThat(PropagatedContext.get().getAllElements()).singleElement()
					.isInstanceOfSatisfying(AcpPropagatedIdentity.class,
							element -> assertThat(element.authentication()).isSameAs(BOB));
			}
			assertThat(PropagatedContext.get()).isSameAs(inherited);
			assertThat(security.username()).contains("alice");

			try (AcpIdentityScope.Scope noOne = scope.open(null)) {
				assertThat(security.getAuthentication()).isEmpty();
				assertThat(ServerRequestContext.currentRequest()).isEmpty();
			}
			assertThat(PropagatedContext.get()).isSameAs(inherited);
		}
		assertThat(PropagatedContext.find()).isEmpty();
		assertThat(security.getAuthentication()).isEmpty();
	}

	@Test
	void aThreadRunningAsAnIdentityIsThatUser() {
		AcpIdentityContext.runAs(new AcpIdentity("carol", null, Set.of("ADJUSTER"), null), () -> {
			assertThat(security.username()).contains("carol");
			assertThat(security.hasRole("ADJUSTER")).isTrue();
		});
		AcpIdentityContext.runAs(mapper.toIdentity(BOB), () -> assertThat(security.getAuthentication()).containsSame(BOB));
	}

	@Test
	void aReactiveHandlerCarriesTheUserInItsPropagatedContext() {
		Mono<String> who = Mono.deferContextual(context -> Mono.just(ReactorPropagation
			.findContextElement(context, AcpPropagatedIdentity.class)
			.map(element -> (element.authentication() != null) ? element.authentication().getName() : "-")
			.orElse("(none)")));

		Context bob = scope.contextWith(Context.empty(), mapper.toIdentity(BOB));
		assertThat(who.contextWrite(bob).block()).isEqualTo("bob");
		// The handler's context replaces any the chain had: another request's, an earlier user.
		Context request = ReactorPropagation.addContextElement(Context.empty(), new ServerHttpRequestContext(request(ALICE)));
		Context alice = scope.contextWith(scope.contextWith(request, mapper.toIdentity(BOB)), mapper.toIdentity(ALICE));
		assertThat(who.contextWrite(alice).block()).isEqualTo("alice");
		assertThat(ReactorPropagation.findAllContextElements(alice, AcpPropagatedIdentity.class)).hasSize(1);
		assertThat(ServerRequestContext.currentRequest(alice)).isEmpty();
		assertThat(who.contextWrite(scope.contextWith(Context.empty(), null)).block()).isEqualTo("-");
	}

	@Test
	void theCaptureReadsTheSendingRequestsUserOnTheThreadAndInTheReactorContext() {
		MicronautSecurityIdentityCapture capture = new MicronautSecurityIdentityCapture(security, mapper);

		assertThat(capture.capture()).isNull();
		ServerRequestContext.with(request(BOB), (Runnable) () -> assertThat(capture.capture()).isEqualTo(mapper.toIdentity(BOB)));

		Context request = ReactorPropagation.addContextElement(Context.empty(), new ServerHttpRequestContext(request(BOB)));
		assertThat(capture.capture(request).block()).extracting(AcpIdentity::nativeIdentity).isSameAs(BOB);
		Context anonymous = ReactorPropagation.addContextElement(Context.empty(),
				new ServerHttpRequestContext(request(null)));
		assertThat(capture.capture(anonymous).blockOptional()).isEmpty();
		assertThat(capture.capture(Context.empty()).blockOptional()).isEmpty();
	}

	@Test
	void theIdentityMapperOfTheHttpHostMapsAnAuthenticationAndNamesAnyOtherPrincipal() {
		var identities = new AcpSecurityBeans().acpIdentityMapper(mapper);

		assertThat(identities.identityOf(BOB)).extracting(AcpIdentity::issuer).isEqualTo("https://desk");
		assertThat(identities.identityOf(() -> "plain")).extracting(AcpIdentity::subject).isEqualTo("plain");
	}

	private static MutableHttpRequest<Object> request(Principal user) {
		MutableHttpRequest<Object> request = HttpRequest.GET("/claims");
		if (user != null) {
			request.setUserPrincipal(user);
		}
		return request;
	}

	/** An authentication whose name is {@code name}, which Micronaut's own builder refuses. */
	private static Authentication named(String name) {
		return new Authentication() {
			@Override
			public Map<String, Object> getAttributes() {
				return Map.of();
			}

			@Override
			public String getName() {
				return name;
			}
		};
	}

}
