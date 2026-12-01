/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spec;

import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The caller derived from a signed-in user, added to the messages a person sends. */
class DerivedCallersTest {

	private static final AcpIdentity BOB = new AcpIdentity("bob", "https://idp", List.of("ROLE_SECRET"), "native");

	private static final AcpCaller DERIVED = new AcpCaller("bob", null, Map.of("issuer", "https://idp"));

	@Test
	void theDerivedCallerIsTheSubjectAndIssuerOnly() {
		assertThat(AcpCaller.of(BOB)).isEqualTo(DERIVED);
		assertThat(AcpCaller.of(AcpIdentity.of("carol"))).isEqualTo(new AcpCaller("carol"));
	}

	@Test
	void eachSessionRequestAndAnswerGetsTheCallerUnlessItNamesOne() {
		List<Object> messages = List.of(
				new AcpSchema.PromptRequest("s", List.of(new AcpSchema.TextContent("hi"))),
				new AcpSchema.NewSessionRequest("/w", List.of()),
				new AcpSchema.LoadSessionRequest("s", "/w", List.of()),
				new AcpSchema.ResumeSessionRequest("s", "/w", List.of()),
				new AcpSchema.ForkSessionRequest("s", "/w", List.of()),
				new RequestPermissionResponse(new PermissionSelected("allow")), CreateElicitationResponse.decline());
		for (Object message : messages) {
			Object derived = DerivedCallers.withCaller(message, BOB);
			assertThat(AcpCaller.fromMeta(metaOf(derived))).as(message.getClass().getSimpleName()).contains(DERIVED);
			Object again = DerivedCallers.withCaller(derived, AcpIdentity.of("carol"));
			assertThat(again).as("a named caller is kept").isSameAs(derived);
			assertThat(DerivedCallers.withCaller(message, null)).isSameAs(message);
		}
		Object other = new AcpSchema.CancelNotification("s");
		assertThat(DerivedCallers.withCaller(other, BOB)).isSameAs(other);
		Map<String, Object> raw = Map.of("sessionId", "s");
		assertThat(DerivedCallers.withCaller(raw, BOB)).isSameAs(raw);
	}

	@Test
	void theSessionGuardReadsTheSessionIdOfMapsAndRecords() {
		assertThat(SessionGuard.sessionIdOf(Map.of("sessionId", "s1"))).isEqualTo("s1");
		assertThat(SessionGuard.sessionIdOf(Map.of("sessionId", 7))).isNull();
		assertThat(SessionGuard.sessionIdOf(new AcpSchema.CancelNotification("s2"))).isEqualTo("s2");
		assertThat(SessionGuard.sessionIdOf(new AcpSchema.NewSessionRequest("/w", List.of()))).isNull();
		assertThat(SessionGuard.sessionIdOf("text")).isNull();
		assertThat(SessionGuard.sessionIdOf(null)).isNull();
	}

	private static Map<String, Object> metaOf(Object message) {
		if (message instanceof AcpSchema.PromptRequest r) {
			return r.meta();
		}
		if (message instanceof AcpSchema.NewSessionRequest r) {
			return r.meta();
		}
		if (message instanceof AcpSchema.LoadSessionRequest r) {
			return r.meta();
		}
		if (message instanceof AcpSchema.ResumeSessionRequest r) {
			return r.meta();
		}
		if (message instanceof AcpSchema.ForkSessionRequest r) {
			return r.meta();
		}
		if (message instanceof RequestPermissionResponse r) {
			return r.meta();
		}
		return ((CreateElicitationResponse) message).meta();
	}

}
