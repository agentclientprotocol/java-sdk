/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.time.Duration;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.integration.AcpHost;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * The {@link AcpHost} of an agent served on Micronaut's own HTTP server: it owns the
 * framework-neutral {@link AcpHttpEndpoint} that {@link AcpHttpController},
 * {@link AcpGetFilter} and {@link AcpWebSocket} hand their requests to. Starting it starts the endpoint's keep-alive;
 * stopping it closes every connection as {@link AcpHttpEndpoint#closeGracefully()} does, bounded
 * by the endpoint's shutdown timeout. Micronaut's server owns the port, so {@link #port()} is
 * always empty. Safe for use from several threads.
 */
final class AcpEndpointHost implements AcpHost {

	private static final Logger logger = LoggerFactory.getLogger(AcpEndpointHost.class);

	private final AcpHttpEndpoint endpoint;

	private final CompletableFuture<@Nullable Void> termination = new CompletableFuture<>();

	private final Object lock = new Object();

	private boolean started;

	private @Nullable CompletableFuture<@Nullable Void> stopped;

	AcpEndpointHost(AcpHttpEndpoint endpoint) {
		this.endpoint = endpoint;
	}

	/**
	 * Returns the endpoint the server's routes hand their requests to.
	 * @return the endpoint
	 */
	AcpHttpEndpoint endpoint() {
		return endpoint;
	}

	@Override
	public void start() {
		synchronized (lock) {
			if (started || stopped != null) {
				return;
			}
			endpoint.start();
			started = true;
		}
	}

	@Override
	public CompletionStage<@Nullable Void> stopGracefully() {
		synchronized (lock) {
			CompletableFuture<@Nullable Void> current = stopped;
			if (current == null) {
				// The endpoint's close is bounded by its own shutdown timeout and never errors.
				current = endpoint.closeGracefully()
					.onErrorResume(error -> {
						logger.warn("Closing the ACP endpoint failed: {}", error.toString());
						return Mono.empty();
					})
					.toFuture();
				current = current.whenComplete((ignored, error) -> termination.complete(null));
				stopped = current;
			}
			return current;
		}
	}

	@Override
	public void stop(Duration timeout) {
		CompletableFuture<@Nullable Void> stopping = stopGracefully().toCompletableFuture();
		try {
			stopping.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			logger.warn("Interrupted while closing the ACP endpoint");
		}
		catch (ExecutionException | TimeoutException ex) {
			// Nothing closes faster than the endpoint's own bounded close, which goes on.
			logger.warn("The ACP endpoint did not close within {}: {}", timeout, ex.toString());
		}
	}

	@Override
	public CompletionStage<@Nullable Void> termination() {
		return termination.minimalCompletionStage();
	}

	@Override
	public OptionalInt port() {
		return OptionalInt.empty();
	}

	/**
	 * The configured path as Micronaut routes it: with a leading slash, without a trailing one.
	 * @param configured {@code acp.agent.transport.http.path}
	 * @return the path
	 */
	static String path(String configured) {
		String withSlash = configured.startsWith("/") ? configured : "/" + configured;
		return (withSlash.length() > 1 && withSlash.endsWith("/")) ? withSlash.substring(0, withSlash.length() - 1)
				: withSlash;
	}

}
