/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.util.Map;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An application without Micronaut's HTTP server (run in the module's {@code without-http-server}
 * test execution, which leaves it off the classpath): asking for HTTP fails the startup, naming
 * what to add, instead of answering 404 on a path no route serves.
 */
@Tag("without-http-server")
class WithoutHttpServerTest {

	@Test
	void httpWithoutMicronautsServerFailsNamingTheModules() {
		assertThatThrownBy(() -> ApplicationContext.run(Map.of(TestAgents.ECHO, "true", "acp.agent.transport.type", "http")))
			.hasStackTraceContaining("acp.agent.transport.type=http serves the agent on Micronaut's HTTP server")
			.hasStackTraceContaining("io.micronaut:micronaut-http-server-netty")
			.hasStackTraceContaining("io.micronaut:micronaut-websocket");
	}

	/** A request that is not a server's (no body of its own) reads as empty. */
	@Test
	void aRequestThatIsNotAServersHasNoBody() {
		byte[] body = new MicronautExchange(HttpRequest.POST("/acp", "ignored")).body(16).block();
		assertThat(body).isEmpty();
	}

}
