/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.identity;

import java.security.Principal;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The identity value, its context, the session check and the owners record. */
class AcpIdentityTest {

	@Test
	void anIdentityIsItsIssuerAndSubject() {
		AcpIdentity bob = new AcpIdentity("bob", "https://idp", List.of("ROLE_A"), "native");
		AcpIdentity refreshed = new AcpIdentity("bob", "https://idp", List.of("ROLE_A", "ROLE_B"), null);
		AcpIdentity otherIssuer = new AcpIdentity("bob", "https://other", List.of(), null);

		assertThat(bob).isEqualTo(refreshed).hasSameHashCodeAs(refreshed);
		assertThat(bob).isNotEqualTo(otherIssuer).isNotEqualTo(AcpIdentity.of("bob")).isNotEqualTo("bob");
		assertThat(bob.subject()).isEqualTo("bob");
		assertThat(bob.issuer()).isEqualTo("https://idp");
		assertThat(bob.authorities()).containsExactly("ROLE_A");
		assertThat(bob.hasAuthority("ROLE_A")).isTrue();
		assertThat(bob.hasAuthority("ROLE_B")).isFalse();
		assertThat(bob.nativeIdentity()).isEqualTo("native");
		assertThat(bob.nativeIdentity(String.class)).contains("native");
		assertThat(bob.nativeIdentity(Integer.class)).isEmpty();
		assertThat(bob.toString()).contains("bob", "https://idp", "ROLE_A").doesNotContain("native");
		assertThat(AcpIdentity.of("carol").toString()).doesNotContain("issuer");
	}

	@Test
	void aPrincipalIsItsOwnNativeIdentity() {
		Principal alice = () -> "alice";
		AcpIdentity identity = AcpIdentity.of(alice);

		assertThat(identity).isEqualTo(AcpIdentity.of("alice"));
		assertThat(identity.principal()).isSameAs(alice);
		assertThat(AcpIdentity.of("dave").principal().getName()).isEqualTo("dave");
		assertThat(AcpIdentity.of((Principal) null)).isNull();
		assertThat(AcpIdentity.of((Principal) () -> " ")).isNull();
		assertThat(AcpIdentity.of((Principal) () -> null)).isNull();
	}

	@Test
	void anIdentityNeedsASubjectAndNoNullAuthority() {
		assertThatThrownBy(() -> AcpIdentity.of(" ")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AcpIdentity("bob", null, java.util.Arrays.asList("A", null), null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theContextCarriesAnIdentityOnTheChainAndOnTheThread() throws Exception {
		AcpIdentity bob = AcpIdentity.of("bob");

		assertThat(AcpIdentityContext.read(AcpIdentityContext.with(bob))).contains(bob);
		assertThat(AcpIdentityContext.read(AcpIdentityContext.with(null))).isEmpty();
		assertThat(AcpIdentityContext.read(AcpIdentityContext.put(Context.of("k", "v"), bob))).contains(bob);
		assertThat(AcpIdentityContext.read(AcpIdentityContext.put(Context.of(AcpIdentityContext.with(bob)), null)))
			.isEmpty();
		assertThat(AcpIdentityContext.current()).isNull();
		assertThat(AcpIdentityContext.callAs(bob, AcpIdentityContext::current)).isEqualTo(bob);
		AcpIdentityContext.runAs(bob, () -> AcpIdentityContext.runAs(null, () -> assertThat(AcpIdentityContext.current()).isNull()));
		assertThat(AcpIdentityContext.current()).isNull();
		assertThatThrownBy(() -> AcpIdentityContext.runAs(bob, () -> {
			throw new IllegalStateException("boom");
		})).hasMessage("boom");
	}

	@Test
	void resolvingPrefersTheChainThenTheThreadThenTheCapture() throws Exception {
		AcpIdentity bob = AcpIdentity.of("bob");
		AcpIdentity alice = AcpIdentity.of("alice");
		AcpIdentity carol = AcpIdentity.of("carol");
		AcpIdentityCapture onThread = () -> alice;
		AcpIdentityCapture reactive = new AcpIdentityCapture() {
			@Override
			public AcpIdentity capture() {
				return alice;
			}

			@Override
			public Mono<AcpIdentity> capture(reactor.util.context.ContextView context) {
				return Mono.just(carol);
			}
		};

		assertThat(AcpIdentityContext.resolve(AcpIdentityContext.with(bob), onThread).block()).isEqualTo(bob);
		assertThat(AcpIdentityContext.callAs(bob, () -> AcpIdentityContext.resolve(Context.empty(), onThread).block()))
			.isEqualTo(bob);
		assertThat(AcpIdentityContext.resolve(Context.empty(), onThread).block()).isEqualTo(alice);
		assertThat(AcpIdentityContext.resolve(Context.empty(), reactive).block()).isEqualTo(carol);
		assertThat(AcpIdentityContext.resolve(Context.empty(), () -> null).block()).isNull();
		assertThat(AcpIdentityContext.resolve(Context.empty(), null).block()).isNull();
	}

	@Test
	void aCallDecidedToBeForNoOneAsksNoCapture() throws Exception {
		AcpIdentity bob = AcpIdentity.of("bob");
		AcpIdentity alice = AcpIdentity.of("alice");
		AcpIdentityCapture capture = () -> bob;
		Context none = AcpIdentityContext.put(Context.empty(), null);

		assertThat(AcpIdentityContext.read(none)).isEmpty();
		assertThat(AcpIdentityContext.resolve(none, capture).block()).isNull();
		assertThat(AcpIdentityContext.callAs(null, () -> AcpIdentityContext.resolve(Context.empty(), capture).block()))
			.isNull();
		// the call's own context wins over the thread's
		assertThat(AcpIdentityContext.callAs(alice, () -> AcpIdentityContext.resolve(none, capture).block())).isNull();
		assertThat(AcpIdentityContext.callAs(null,
				() -> AcpIdentityContext.resolve(AcpIdentityContext.with(alice), capture).block()))
			.isEqualTo(alice);

		assertThat(AcpIdentityContext.resolveOnThread(capture)).isEqualTo(bob);
		assertThat(AcpIdentityContext.resolveOnThread(null)).isNull();
		assertThat(AcpIdentityContext.callAs(alice, () -> AcpIdentityContext.resolveOnThread(capture))).isEqualTo(alice);
		assertThat(AcpIdentityContext.callAs(null, () -> AcpIdentityContext.resolveOnThread(capture))).isNull();
	}

	@Test
	void ownersAreRecordedAndTheDefaultCheckAdmitsOnlyThem() {
		AcpSessionOwners owners = new AcpSessionOwners();
		AcpIdentity bob = AcpIdentity.of("bob");
		owners.record("s1", bob);

		assertThat(owners.owner("s1")).contains(bob);
		owners.record("s1", null);
		assertThat(owners.owner("s1")).isEmpty();
		owners.record("s2", bob);
		owners.remove("s2");
		assertThat(owners.owner("s2")).isEmpty();

		AcpSessionAccess ownerOnly = AcpSessionAccess.ownerOnly();
		assertThat(ownerOnly.permits("s", "session/prompt", bob, AcpIdentity.of("bob"))).isTrue();
		assertThat(ownerOnly.permits("s", "session/prompt", bob, AcpIdentity.of("carol"))).isFalse();
		assertThat(ownerOnly.permits("s", "session/prompt", bob, null)).isFalse();
		assertThat(ownerOnly.permits("s", "session/prompt", null, null)).isTrue();
		assertThat(AcpSessionAccess.anyone().permits("s", "session/prompt", bob, null)).isTrue();
	}

	@Test
	void anAttributedAnswerHasAValue() {
		assertThat(new Attributed<>("yes", null).identity()).isNull();
		assertThatThrownBy(() -> new Attributed<>(null, null)).isInstanceOf(IllegalArgumentException.class);
		assertThat(Set.of(new Attributed<>("yes", AcpIdentity.of("a")))).hasSize(1);
	}

}
