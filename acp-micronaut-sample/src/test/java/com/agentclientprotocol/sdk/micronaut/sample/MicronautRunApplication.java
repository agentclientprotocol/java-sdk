/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.sample;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.runtime.Micronaut;
import io.micronaut.runtime.server.event.ServerShutdownEvent;
import jakarta.inject.Singleton;

/**
 * The sample's agent started the usual Micronaut way, with {@code Micronaut.run}, which starts the
 * embedded HTTP server and registers Micronaut's own shutdown hook beside the runtime's. The
 * sample itself starts without it (see {@link Application}).
 */
public final class MicronautRunApplication {

	/** Milliseconds that a listener holds up the server's stop, with the server's monitor held. */
	static final String SLOW_SERVER_STOP = "test.slow-server-stop";

	private MicronautRunApplication() {
	}

	public static void main(String[] args) {
		Micronaut.build(args).mainClass(Application.class).banner(false).start();
	}

	/**
	 * A server whose stop takes a while, as an application's with more to stop does: Micronaut's
	 * hook then still holds the server's monitor, before it stops the context, when the runtime's
	 * hook has closed the agent and goes on to close the context.
	 */
	@Singleton
	@Requires(property = SLOW_SERVER_STOP)
	static class SlowServerStop implements ApplicationEventListener<ServerShutdownEvent> {

		private final long millis;

		SlowServerStop(@Value("${" + SLOW_SERVER_STOP + "}") long millis) {
			this.millis = millis;
		}

		@Override
		public void onApplicationEvent(ServerShutdownEvent event) {
			try {
				Thread.sleep(millis);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}

	}

}
