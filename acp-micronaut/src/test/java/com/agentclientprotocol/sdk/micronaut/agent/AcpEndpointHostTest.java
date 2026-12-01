/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransportOptions;
import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.http.server.AcpHttpExchange;
import com.agentclientprotocol.sdk.http.server.AcpHttpReply;
import com.agentclientprotocol.sdk.http.server.AcpWsHandshake;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AcpEndpointHost}: one start, one graceful close however often it is asked for, and a
 * bounded stop that returns even when the endpoint's close does not finish or fails.
 */
class AcpEndpointHostTest {

	@Test
	void startsOnceAndClosesOnce() {
		FakeEndpoint endpoint = new FakeEndpoint(Mono.empty());
		AcpEndpointHost host = new AcpEndpointHost(endpoint);

		host.start();
		host.start();
		assertThat(endpoint.starts).hasValue(1);
		assertThat(host.port()).isEmpty();
		assertThat(host.endpoint()).isSameAs(endpoint);

		host.stop(Duration.ofSeconds(1));
		host.stopGracefully();
		assertThat(endpoint.closes).hasValue(1);
		assertThat(host.termination().toCompletableFuture()).isCompleted();
		host.start(); // a start after the stop does nothing
		assertThat(endpoint.starts).hasValue(1);
	}

	@Test
	void aStopReturnsWhenTheCloseDoesNotFinishOrFails() {
		AcpEndpointHost hanging = new AcpEndpointHost(new FakeEndpoint(Mono.never()));
		long start = System.nanoTime();
		hanging.stop(Duration.ofMillis(100));
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
		assertThat(hanging.termination().toCompletableFuture()).isNotDone();

		AcpEndpointHost failing = new AcpEndpointHost(new FakeEndpoint(Mono.error(new IllegalStateException("boom"))));
		failing.stop(Duration.ofSeconds(1));
		assertThat(failing.termination().toCompletableFuture()).isCompleted();
	}

	@Test
	void anInterruptedStopReturnsAndKeepsTheInterrupt() {
		AcpEndpointHost host = new AcpEndpointHost(new FakeEndpoint(Mono.never()));
		Thread.currentThread().interrupt();
		try {
			host.stop(Duration.ofSeconds(30));
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
		finally {
			Thread.interrupted();
		}
	}

	@Test
	void thePathHasOneLeadingSlashAndNoTrailingOne() {
		assertThat(AcpEndpointHost.path("/acp")).isEqualTo("/acp");
		assertThat(AcpEndpointHost.path("acp/")).isEqualTo("/acp");
		assertThat(AcpEndpointHost.path("/")).isEqualTo("/");
	}

	/** An endpoint whose close is the given Mono; it counts starts and closes. */
	static final class FakeEndpoint implements AcpHttpEndpoint {

		final AtomicInteger starts = new AtomicInteger();

		final AtomicInteger closes = new AtomicInteger();

		private final Mono<Void> close;

		FakeEndpoint(Mono<Void> close) {
			this.close = close;
		}

		@Override
		public StreamableHttpAcpAgentTransportOptions options() {
			return StreamableHttpAcpAgentTransportOptions.defaults();
		}

		@Override
		public Mono<AcpHttpReply> handle(AcpHttpExchange exchange) {
			return Mono.empty();
		}

		@Override
		public AcpWsHandshake webSocketHandshake(AcpHttpExchange handshake) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void start() {
			starts.incrementAndGet();
		}

		@Override
		public Mono<Void> closeGracefully() {
			closes.incrementAndGet();
			return close;
		}

		@Override
		public int activeConnectionCount() {
			return 0;
		}

		@Override
		public void setExceptionHandler(Consumer<Throwable> handler) {
		}

	}

}
