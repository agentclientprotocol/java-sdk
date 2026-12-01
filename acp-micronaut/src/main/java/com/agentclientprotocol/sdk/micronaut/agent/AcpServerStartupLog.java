/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs where the agent is served once Micronaut's HTTP server has bound its port, at INFO:
 * {@code ACP agent listening on port <port>, path <path>}, the port the operating system chose for
 * {@code micronaut.server.port=-1} included. Logs nothing when no agent is served over HTTP.
 * Tells the runtime that the server has started, whatever the transport, so that closing the
 * context on SIGTERM stops the server first, as Micronaut's own hook does.
 */
@Singleton
@Requires(bean = AcpAgentRuntime.class)
final class AcpServerStartupLog implements ApplicationEventListener<ServerStartupEvent> {

	private static final Logger logger = LoggerFactory.getLogger(AcpAgentRuntime.class);

	private final AcpAgentRuntime runtime;

	private final AcpAgentConfiguration config;

	AcpServerStartupLog(AcpAgentRuntime runtime, AcpAgentConfiguration config) {
		this.runtime = runtime;
		this.config = config;
	}

	@Override
	public void onApplicationEvent(ServerStartupEvent event) {
		runtime.serverStarted(event.getSource());
		if (runtime.endpoint() != null) {
			logger.info("ACP agent listening on port {}, path {}", event.getSource().getPort(),
					AcpEndpointHost.path(config.getTransport().getHttp().getPath()));
		}
	}

}
