/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.time.Duration;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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
 * by the endpoint's shutdown timeout, and then waits until Micronaut has written the end of each
 * SSE stream the endpoint answered with ({@link #streamOpened()}), at most {@link #WRITE_BOUND}:
 * ending a stream only hands its last frame to Micronaut, which writes it on the event loop, and
 * an event loop that stops first loses it. Micronaut's server owns the port, so {@link #port()}
 * is always empty. Safe for use from several threads.
 */
final class AcpEndpointHost implements AcpHost {

	private static final Logger logger = LoggerFactory.getLogger(AcpEndpointHost.class);

	/** How long stopping waits for Micronaut to write the streams' ends, once they have ended. */
	static final Duration WRITE_BOUND = Duration.ofSeconds(2);

	private final AcpHttpEndpoint endpoint;

	private final CompletableFuture<@Nullable Void> termination = new CompletableFuture<>();

	private final Object lock = new Object();

	private boolean started;

	private @Nullable CompletableFuture<@Nullable Void> stopped;

	/** The SSE streams whose end Micronaut has not written yet. */
	private final Set<StreamEnd> unwritten = ConcurrentHashMap.newKeySet();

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
				current = current.<@Nullable Void>thenCompose(ignored -> allWritten())
					.whenComplete((ignored, error) -> termination.complete(null));
				stopped = current;
			}
			return current;
		}
	}

	/**
	 * Records an SSE stream the endpoint answered with, which stopping waits for until Micronaut
	 * has written its end.
	 * @return what to run once Micronaut has written the stream's end, or given up on its
	 * connection
	 */
	Runnable streamOpened() {
		StreamEnd end = new StreamEnd(unwritten);
		unwritten.add(end);
		return end;
	}

	/** Completes once every recorded stream's end is written, or after {@link #WRITE_BOUND}. */
	private CompletableFuture<@Nullable Void> allWritten() {
		CompletableFuture<?>[] pending = unwritten.stream().map(StreamEnd::written).toArray(CompletableFuture<?>[]::new);
		return CompletableFuture.allOf(pending)
			.<@Nullable Void>handle((ignored, error) -> null)
			.completeOnTimeout(null, WRITE_BOUND.toMillis(), TimeUnit.MILLISECONDS);
	}

	/** One SSE stream's end: run once Micronaut has written it. */
	private static final class StreamEnd implements Runnable {

		private final Set<StreamEnd> unwritten;

		private final CompletableFuture<@Nullable Void> written = new CompletableFuture<>();

		StreamEnd(Set<StreamEnd> unwritten) {
			this.unwritten = unwritten;
		}

		CompletableFuture<@Nullable Void> written() {
			return written;
		}

		@Override
		public void run() {
			unwritten.remove(this);
			written.complete(null);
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
