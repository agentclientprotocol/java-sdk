/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.http.server.AcpWsHandler;
import com.agentclientprotocol.sdk.http.server.AcpWsHandshake;
import com.agentclientprotocol.sdk.http.server.AcpWsOutbound;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketSession;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AcpWebSocket} against a stand-in Micronaut session: every socket event reaches the
 * endpoint's handler, the client's close is answered, the code this side sent is the one reported,
 * and an upgrade the handshake filter did not accept opens no connection.
 */
class AcpWebSocketTest {

	private final AcpWebSocket socket = new AcpWebSocket();

	private final FakeSession session = new FakeSession();

	private final Recorder handler = new Recorder();

	@Test
	void eventsReachTheEndpointAndTheClientsCloseIsAnswered() {
		AtomicReference<AcpWsOutbound> outbound = new AtomicReference<>();
		socket.open(session.proxy(), accepted(outbound));

		socket.message("{\"jsonrpc\":\"2.0\"}", session.proxy());
		RuntimeException failure = new IllegalStateException("corrupt frame");
		socket.error(failure, session.proxy());
		assertThat(outbound.get().sendText("out").toCompletableFuture()).isCompleted();
		assertThat(session.sent).containsExactly("out");

		// 1005 (no status) may not be sent back: the answer is a normal close.
		socket.close(new CloseReason(1005, ""), session.proxy());

		assertThat(handler.events).containsExactly("text {\"jsonrpc\":\"2.0\"}", "error corrupt frame", "close 1005");
		assertThat(session.closedWith.get()).isEqualTo(CloseReason.NORMAL);
		// A second close event, as Micronaut's channel teardown sends, changes nothing.
		socket.close(CloseReason.ABNORMAL_CLOSURE, session.proxy());
		socket.message("late", session.proxy());
		socket.error(failure, session.proxy());
		assertThat(handler.events).hasSize(3);
	}

	@Test
	void aCloseThisSideSentIsReportedWithItsCode() {
		AtomicReference<AcpWsOutbound> outbound = new AtomicReference<>();
		socket.open(session.proxy(), accepted(outbound));

		CompletableFuture<Void> closing = outbound.get().close(1001, "going away").toCompletableFuture();
		assertThat(session.closedWith.get().getCode()).isEqualTo(1001);
		assertThat(closing).isNotDone();

		// Micronaut reports the channel's end as 1006; the endpoint hears the 1001 it sent.
		socket.close(CloseReason.ABNORMAL_CLOSURE, session.proxy());
		assertThat(closing).isCompleted();
		assertThat(handler.events).containsExactly("close 1001");
	}

	@Test
	void aClosedSessionNeitherSendsNorClosesAgain() {
		AtomicReference<AcpWsOutbound> outbound = new AtomicReference<>();
		socket.open(session.proxy(), accepted(outbound));
		session.open.set(false);

		assertThat(outbound.get().close(1000, "done").toCompletableFuture()).isCompleted();
		assertThat(outbound.get().sendText("lost").toCompletableFuture()).isCompletedExceptionally();
		assertThat(session.closedWith.get()).isNull();
	}

	@Test
	void anUpgradeTheHandshakeDidNotAcceptIsClosed() {
		socket.open(session.proxy(), HttpRequest.GET("/acp"));

		assertThat(session.closedWith.get()).isEqualTo(CloseReason.INTERNAL_ERROR);
		socket.message("ignored", session.proxy());
		assertThat(handler.events).isEmpty();
	}

	private MutableHttpRequest<?> accepted(AtomicReference<AcpWsOutbound> outbound) {
		AcpWsHandshake.Accepted accepted = new AcpWsHandshake.Accepted() {

			@Override
			public Map<String, String> headers() {
				return Map.of();
			}

			@Override
			public long maxTextMessageBytes() {
				return 1024;
			}

			@Override
			public Duration idleTimeout() {
				return Duration.ofMinutes(1);
			}

			@Override
			public AcpWsHandler open(AcpWsOutbound socketOutbound) {
				outbound.set(socketOutbound);
				return handler;
			}

		};
		MutableHttpRequest<?> request = HttpRequest.GET("/acp");
		request.setAttribute(AcpGetFilter.ACCEPTED, accepted);
		return request;
	}

	/** Records the socket events the endpoint receives. */
	private static final class Recorder implements AcpWsHandler {

		final List<String> events = new CopyOnWriteArrayList<>();

		@Override
		public void onText(String text) {
			events.add("text " + text);
		}

		@Override
		public void onClose(int code, @Nullable String reason) {
			events.add("close " + code);
		}

		@Override
		public void onError(Throwable error) {
			events.add("error " + error.getMessage());
		}

	}

	/** A Micronaut session that records what is sent and how it was closed. */
	private static final class FakeSession {

		final AtomicBoolean open = new AtomicBoolean(true);

		final AtomicReference<CloseReason> closedWith = new AtomicReference<>();

		final List<Object> sent = new CopyOnWriteArrayList<>();

		private final WebSocketSession proxy = (WebSocketSession) Proxy.newProxyInstance(
				WebSocketSession.class.getClassLoader(), new Class<?>[] { WebSocketSession.class },
				(self, method, args) -> switch (method.getName()) {
					case "isOpen" -> open.get();
					case "sendAsync" -> {
						if (!open.get()) {
							throw new IllegalStateException("Session closed");
						}
						sent.add(args[0]);
						yield CompletableFuture.completedFuture(args[0]);
					}
					case "close" -> {
						closedWith.set((CloseReason) args[0]);
						yield null;
					}
					case "hashCode" -> System.identityHashCode(self);
					case "equals" -> self == args[0];
					case "toString" -> "FakeSession";
					default -> throw new UnsupportedOperationException(method.getName());
				});

		WebSocketSession proxy() {
			return proxy;
		}

	}

}
