/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.sample;

import com.agentclientprotocol.sdk.micronaut.agent.AcpAgentConfiguration;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;

/**
 * Starts the agent. Over stdio (the default) standard output carries the protocol, so
 * {@code logback.xml} logs to standard error, and no HTTP server starts; the process exits when
 * its client closes the agent's input. With {@code --acp.agent.transport.type=http} Micronaut's
 * own HTTP server starts too and serves Streamable HTTP and WebSocket on {@code /acp}, on
 * {@code micronaut.server.port}, until stopped. The context is started without
 * {@code Micronaut.run}, which would start the server over stdio as well.
 */
public final class Application {

	private Application() {
	}

	/**
	 * Runs the application.
	 * @param args command-line arguments, which may set properties ({@code --acp.agent...})
	 */
	public static void main(String[] args) {
		start(args);
	}

	/**
	 * Starts the context, and Micronaut's HTTP server when the agent is served over HTTP.
	 * @param args command-line arguments, which may set properties
	 * @return the started context
	 */
	static ApplicationContext start(String... args) {
		ApplicationContext context = ApplicationContext.builder().args(args).mainClass(Application.class).start();
		if (context.getBean(AcpAgentConfiguration.class).toSettings().servesHttp()) {
			context.getBean(EmbeddedServer.class).start();
		}
		return context;
	}

}
