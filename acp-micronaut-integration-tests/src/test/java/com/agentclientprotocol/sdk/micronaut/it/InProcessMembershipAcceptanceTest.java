/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import io.micronaut.context.annotation.Property;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application's {@code AcpSessionAccess} bean replaces the default check: on this desk every
 * adjuster works on every claim, so carol prompts bob's claim, as herself.
 */
@MicronautTest(environments = "desk")
@Property(name = "desk.members", value = "true")
class InProcessMembershipAcceptanceTest {

	@Inject
	EmbeddedServer server;

	@Inject
	DeskAgent agent;

	@Test
	void aMemberPromptsAnotherMembersClaimAsHerself() throws Exception {
		DeskBrowser browser = new DeskBrowser(server.getPort());
		String bobs = browser.post("bob", "/claims", "");

		assertThat(browser.post("carol", "/claims/" + bobs + "/prompt", "look")).isEqualTo("end_turn");

		assertThat(agent.seen).containsExactly("new:bob/[ADJUSTER]/" + Accounts.DESK, "prompt:carol/carol/carol/carol/true");
	}

}
