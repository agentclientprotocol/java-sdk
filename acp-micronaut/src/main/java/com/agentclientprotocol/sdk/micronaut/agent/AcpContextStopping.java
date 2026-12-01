/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.ShutdownEvent;
import jakarta.inject.Singleton;

/**
 * Closes the agent ({@link AcpAgentRuntime#close()}) as the context's stop begins, before any
 * bean is destroyed. The runtime's own {@code @PreDestroy} comes in the context's destroy order,
 * which may put Netty's event loops first: they close every connection when they stop, so an SSE
 * stream would end without its closing comment. With Micronaut's graceful shutdown on, the agent
 * has drained already, and this does nothing more.
 */
@Singleton
@Requires(bean = AcpAgentRuntime.class)
final class AcpContextStopping implements ApplicationEventListener<ShutdownEvent> {

	private final AcpAgentRuntime runtime;

	AcpContextStopping(AcpAgentRuntime runtime) {
		this.runtime = runtime;
	}

	@Override
	public void onApplicationEvent(ShutdownEvent event) {
		runtime.close();
	}

}
