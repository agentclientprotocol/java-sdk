/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import java.net.URI;

import io.quarkus.test.QuarkusUnitTest;
import io.quarkus.test.common.http.TestHTTPResource;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application's {@code AcpSessionAccess} bean replaces the default check: on this desk every
 * adjuster works on every claim, so carol prompts bob's claim, as herself.
 */
class InProcessMembershipTest {

	@RegisterExtension
	static final QuarkusUnitTest app = Desk.inProcess(MembersShareClaims.class);

	@TestHTTPResource("/")
	URI base;

	@Inject
	ClaimsDesk.DeskAgent agent;

	@Test
	void aMemberPromptsAnotherMembersClaimAsHerself() throws Exception {
		String bobs = Desk.post(base, "bob", "claims", "");

		assertThat(Desk.post(base, "carol", "claims/" + bobs + "/prompt", "look")).isEqualTo("end_turn as carol");

		assertThat(agent.seen).containsExactly("new:bob", "prompt:carol/carol/carol/carol [adjuster]");
	}

}
