/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus;

import java.security.Principal;
import java.util.Set;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import io.quarkus.security.identity.SecurityIdentity;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The default mapping of a Quarkus security identity: the principal's name, the roles, a JWT's
 * issuer, and the security identity itself; an anonymous user is no one.
 */
class AcpSecurityIdentityMapperTest {

	private final AcpSecurityIdentityMapper mapper = AcpSecurityIdentityMapper.defaults();

	@Test
	void aSignedInUserIsTheSubjectWithTheRolesAndTheSecurityIdentity() {
		SecurityIdentity bob = identity(() -> "bob", false);
		when(bob.getRoles()).thenReturn(Set.of("adjuster"));

		AcpIdentity identity = mapper.toIdentity(bob);

		assertThat(identity).isNotNull();
		assertThat(identity.subject()).isEqualTo("bob");
		assertThat(identity.issuer()).isNull();
		assertThat(identity.authorities()).containsExactly("adjuster");
		assertThat(identity.nativeIdentity()).isSameAs(bob);
	}

	@Test
	void aJwtsIssuerIsTheIssuer() {
		JsonWebToken token = mock(JsonWebToken.class);
		when(token.getName()).thenReturn("bob");
		when(token.getIssuer()).thenReturn("https://issuer.example");
		SecurityIdentity bob = identity(token, false);

		assertThat(mapper.toIdentity(bob).issuer()).isEqualTo("https://issuer.example");

		when(token.getIssuer()).thenReturn(" ");
		assertThat(mapper.toIdentity(bob).issuer()).isNull();
		when(token.getIssuer()).thenReturn(null);
		assertThat(mapper.toIdentity(bob).issuer()).isNull();
	}

	@Test
	void anAnonymousOrNamelessUserIsNoOne() {
		assertThat(mapper.toIdentity(identity(() -> "anonymous", true))).isNull();
		assertThat(mapper.toIdentity(identity(null, false))).isNull();
		assertThat(mapper.toIdentity(identity(() -> " ", false))).isNull();
		assertThat(mapper.toIdentity(identity(() -> null, false))).isNull();
	}

	@Test
	void theJwtApiIsLookedForOnce() {
		assertThat(JwtIssuers.isPresent("org.eclipse.microprofile.jwt.JsonWebToken")).isTrue();
		assertThat(JwtIssuers.isPresent("org.example.NoSuchToken")).isFalse();
	}

	private static SecurityIdentity identity(Principal principal, boolean anonymous) {
		SecurityIdentity identity = mock(SecurityIdentity.class);
		when(identity.getPrincipal()).thenReturn(principal);
		when(identity.isAnonymous()).thenReturn(anonymous);
		return identity;
	}

}
