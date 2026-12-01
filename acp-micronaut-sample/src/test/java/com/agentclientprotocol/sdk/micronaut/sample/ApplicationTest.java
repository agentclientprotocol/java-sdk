/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.sample;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sample starts Micronaut's HTTP server only when the agent is served over HTTP, so a stdio (or
 * in-process) run opens no port and exits as soon as its client is done.
 */
class ApplicationTest {

	@Test
	void theServerStartsOnlyForHttp() {
		try (ApplicationContext http = Application.start("--acp.agent.transport.type=http",
				"--micronaut.server.port=-1")) {
			assertThat(http.getBean(EmbeddedServer.class).isRunning()).isTrue();
		}
		try (ApplicationContext inProcess = Application.start("--acp.agent.transport.type=in-process")) {
			assertThat(inProcess.getBean(EmbeddedServer.class).isRunning()).isFalse();
		}
	}

}
