/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

import com.agentclientprotocol.sdk.http.server.AcpWsHandler;
import com.agentclientprotocol.sdk.http.server.AcpWsHandshake;
import com.agentclientprotocol.sdk.http.server.AcpWsOutbound;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnClose;
import io.micronaut.websocket.annotation.OnError;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.annotation.ServerWebSocket;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ACP over WebSocket on Micronaut's own HTTP server, on the same path as
 * {@link AcpHttpController}. Micronaut performs the upgrade once its filters have passed the
 * handshake, {@link AcpGetFilter} last among them; this bean then opens the
 * connection the endpoint accepted and passes it every socket event. Its methods run on the
 * connection's event loop (they are {@code @NonBlocking}), so frames reach the endpoint in order;
 * a {@code micronaut.server.thread-selection} of {@code IO} or {@code BLOCKING} would dispatch them
 * to a pool instead, and is not supported for ACP.
 *
 * <p>The largest message Micronaut accepts is fixed at {@value #MAX_MESSAGE_BYTES} bytes, the
 * SDK's default inbound limit: a larger one closes the socket with 1009 before the endpoint sees
 * it. The endpoint applies {@code acp.agent.transport.http.max-post-body-size} as well, so a smaller
 * limit holds; a larger one applies to POST bodies only.
 */
@ServerWebSocket(AcpHttpController.PATH)
@Requires(classes = { Controller.class, ServerWebSocket.class })
@Requires(property = AcpAgentConfiguration.PREFIX + ".enabled", notEquals = StringUtils.FALSE)
@Requires(property = AcpHttpController.TYPE, pattern = AcpHttpController.SERVES_HTTP)
final class AcpWebSocket {

	/** Micronaut's limit on one inbound message: the SDK's default, 16 MB. */
	static final int MAX_MESSAGE_BYTES = 16 * 1024 * 1024;

	private static final Logger logger = LoggerFactory.getLogger(AcpWebSocket.class);

	/** The open connections, by socket. */
	private final Map<WebSocketSession, Socket> sockets = new ConcurrentHashMap<>();

	@OnOpen
	@NonBlocking
	void open(WebSocketSession session, HttpRequest<?> request) {
		AcpWsHandshake.Accepted accepted = request
			.getAttribute(AcpGetFilter.ACCEPTED, AcpWsHandshake.Accepted.class)
			.orElse(null);
		if (accepted == null) {
			// The upgrade did not pass the handshake filter: no connection exists.
			logger.warn("ACP WebSocket opened without the endpoint's handshake; closing it");
			session.close(CloseReason.INTERNAL_ERROR);
			return;
		}
		Outbound outbound = new Outbound(session);
		sockets.put(session, new Socket(outbound, accepted.open(outbound)));
	}

	@OnMessage(maxPayloadLength = MAX_MESSAGE_BYTES)
	@NonBlocking
	void message(String text, WebSocketSession session) {
		Socket socket = sockets.get(session);
		if (socket != null) {
			socket.handler().onText(text);
		}
	}

	@OnClose
	@NonBlocking
	void close(CloseReason reason, WebSocketSession session) {
		Socket socket = sockets.remove(session);
		if (socket == null) {
			return;
		}
		Integer sent = socket.outbound().closed();
		if (sent == null) {
			// The client closed: answer its close frame, which Micronaut does not do itself.
			session.close(echo(reason));
			socket.handler().onClose(reason.getCode(), reason.getReason());
		}
		else {
			socket.handler().onClose(sent, reason.getReason());
		}
	}

	@OnError
	@NonBlocking
	void error(Throwable error, WebSocketSession session) {
		Socket socket = sockets.get(session);
		if (socket != null) {
			socket.handler().onError(error);
		}
	}

	/** The close frame that answers the client's: its code, unless that may not be sent. */
	private static CloseReason echo(CloseReason reason) {
		int code = reason.getCode();
		boolean reserved = code == 1005 || code == 1006 || code == 1015;
		return reserved ? CloseReason.NORMAL : reason;
	}

	/** One open connection: the host's outbound side and the endpoint's handler. */
	private record Socket(Outbound outbound, AcpWsHandler handler) {
	}

	/** Sends through a Micronaut WebSocket session; the endpoint sends one frame at a time. */
	private static final class Outbound implements AcpWsOutbound {

		private final WebSocketSession session;

		private final CompletableFuture<Void> closed = new CompletableFuture<>();

		private volatile @Nullable Integer closeSent;

		Outbound(WebSocketSession session) {
			this.session = session;
		}

		@Override
		public CompletionStage<Void> sendText(String text) {
			try {
				return session.sendAsync(text, MediaType.TEXT_PLAIN_TYPE).thenApply(sent -> null);
			}
			catch (RuntimeException ex) {
				// The session has closed.
				return CompletableFuture.failedFuture(ex);
			}
		}

		@Override
		public CompletionStage<Void> close(int code, String reason) {
			if (!session.isOpen()) {
				return CompletableFuture.completedFuture(null);
			}
			closeSent = code;
			// Micronaut writes the close frame, then closes the channel; the close completes
			// this stage through OnClose.
			session.close(new CloseReason(code, reason));
			return closed;
		}

		/**
		 * The socket has closed. Returns the code this side sent, or null when the client (or the
		 * connection) closed it first.
		 */
		@Nullable Integer closed() {
			closed.complete(null);
			return closeSent;
		}

	}

}
