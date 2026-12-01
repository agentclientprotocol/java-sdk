/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.it;

import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.quarkus.AcpSecurityIdentityMapper;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * This application has no Quarkus security: the extension adds none of its security adapter, and
 * the agent is served as before ({@link HttpAgentTest}, {@link ClientBeanTest}).
 */
@QuarkusTest
class WithoutSecurityTest {

	@Inject
	Instance<AcpIdentityScope> scope;

	@Inject
	Instance<AcpIdentityCapture> capture;

	@Inject
	Instance<AcpSecurityIdentityMapper> mapper;

	@Test
	void noSecurityAdapterIsInstalled() {
		assertThat(scope.isResolvable()).isFalse();
		assertThat(capture.isResolvable()).isFalse();
		assertThat(mapper.isResolvable()).isFalse();
	}

}
