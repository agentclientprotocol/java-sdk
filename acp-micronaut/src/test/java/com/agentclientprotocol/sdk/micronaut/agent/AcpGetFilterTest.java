/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import io.micronaut.http.HttpRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which GET Micronaut upgrades: the filter answers every other GET as an SSE request. */
class AcpGetFilterTest {

	@Test
	void anUpgradeNeedsBothHeadersInAnyCase() {
		assertThat(AcpGetFilter.isUpgrade(HttpRequest.GET("/acp")
			.header("Connection", "keep-alive, Upgrade")
			.header("Upgrade", "WebSocket"))).isTrue();
		assertThat(AcpGetFilter.isUpgrade(HttpRequest.GET("/acp").header("Upgrade", "websocket"))).isFalse();
		assertThat(AcpGetFilter.isUpgrade(HttpRequest.GET("/acp").header("Connection", "upgrade"))).isFalse();
		assertThat(AcpGetFilter.isUpgrade(HttpRequest.GET("/acp")
			.header("Connection", "upgrade")
			.header("Upgrade", "h2c"))).isFalse();
	}

}
