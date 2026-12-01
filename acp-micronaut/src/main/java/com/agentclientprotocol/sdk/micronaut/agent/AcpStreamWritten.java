/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.context.event.HttpRequestTerminatedEvent;
import io.micronaut.websocket.annotation.ServerWebSocket;
import jakarta.inject.Singleton;

/**
 * Tells the endpoint's host that Micronaut has written the end of an SSE stream: Micronaut
 * publishes {@code HttpRequestTerminatedEvent} once a response's last content is written and
 * flushed, or its connection is given up. Stopping the host waits for this, so that a stream's
 * closing comment reaches its connection before Netty's event loops stop.
 */
@Singleton
@Requires(classes = { Controller.class, ServerWebSocket.class })
@Requires(bean = AcpAgentRuntime.class)
final class AcpStreamWritten implements ApplicationEventListener<HttpRequestTerminatedEvent> {

	@Override
	public void onApplicationEvent(HttpRequestTerminatedEvent event) {
		event.getSource().getAttribute(AcpReplies.STREAM_WRITTEN, Runnable.class).ifPresent(Runnable::run);
	}

}
