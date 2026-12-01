/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import java.util.function.Function;

import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.http.server.AcpHttpReply;
import com.agentclientprotocol.sdk.http.server.SseFrame;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.ResponseBodyWriter;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.codec.CodecException;
import io.micronaut.websocket.annotation.ServerWebSocket;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Turns the endpoint's {@link AcpHttpReply} into a Micronaut response, written byte for byte as
 * the endpoint made it. Every body goes through {@link RawWriter}, so that
 * no codec of Micronaut's re-encodes it: an SSE stream is not wrapped as Micronaut's own events,
 * and a JSON answer is not parsed or quoted. An SSE stream is a streaming body: Micronaut sends the
 * headers at once, then each frame as the endpoint produces it, flushed, and asks the endpoint for
 * more only as the connection takes the bytes; a client that goes away cancels the frames, and the
 * endpoint keeps what was not written for its next GET.
 */
final class AcpReplies {

	private static final RawWriter WRITER = new RawWriter();

	/** The reply when the endpoint itself fails, which its contract rules out. */
	static final AcpHttpReply SERVER_ERROR = new AcpHttpReply.Body(500, Map.of(), "text/plain", "internal error");

	/** The reply on the path while no agent is served there. */
	static final AcpHttpReply NOT_SERVED = new AcpHttpReply.Empty(404, Map.of());

	private static final Logger logger = LoggerFactory.getLogger(AcpReplies.class);

	/**
	 * The request attribute holding what to run once Micronaut has written the end of the SSE
	 * stream answering the request ({@link AcpStreamWritten}).
	 */
	static final String STREAM_WRITTEN = AcpReplies.class.getName() + ".stream-written";

	private AcpReplies() {
	}

	/**
	 * The response for the endpoint's answer to a request, or for no endpoint ({@code null}: 404,
	 * no agent is served). A failure, which the endpoint's contract rules out, is answered 500.
	 * @param endpoint the endpoint, or null when no agent is served over HTTP
	 * @param handle what the endpoint answers
	 * @return the response
	 */
	static Mono<MutableHttpResponse<RawBody>> answer(@Nullable AcpHttpEndpoint endpoint,
			Function<AcpHttpEndpoint, Mono<AcpHttpReply>> handle) {
		Mono<AcpHttpReply> reply = (endpoint != null) ? Mono.defer(() -> handle.apply(endpoint)) : Mono.just(NOT_SERVED);
		return reply.onErrorResume(error -> {
			logger.warn("ACP request failed: {}", error.toString());
			return Mono.just(SERVER_ERROR);
		}).map(AcpReplies::toResponse);
	}

	/**
	 * The response for the endpoint's answer to a request, as {@link #answer(AcpHttpEndpoint, Function)};
	 * an SSE stream is recorded with the host, so that stopping it waits until Micronaut has
	 * written the stream's end.
	 * @param host the endpoint's host, or null when no agent is served over HTTP
	 * @param request the request answered
	 * @param handle what the endpoint answers
	 * @return the response
	 */
	static Mono<MutableHttpResponse<RawBody>> answer(@Nullable AcpEndpointHost host, HttpRequest<?> request,
			Function<AcpHttpEndpoint, Mono<AcpHttpReply>> handle) {
		if (host == null) {
			return answer((AcpHttpEndpoint) null, handle);
		}
		return answer(host.endpoint(), handle).doOnNext(response -> {
			if (response.getBody().map(RawBody::reply).filter(AcpHttpReply.EventStream.class::isInstance).isPresent()) {
				request.setAttribute(STREAM_WRITTEN, host.streamOpened());
			}
		});
	}

	/**
	 * The response for a reply: its status and headers, and its body as it is.
	 * @param reply the endpoint's reply
	 * @return the response to return from the route
	 */
	static MutableHttpResponse<RawBody> toResponse(AcpHttpReply reply) {
		MutableHttpResponse<RawBody> response = HttpResponse.status(reply.status(), null);
		reply.headers().forEach(response::header);
		if (reply instanceof AcpHttpReply.EventStream stream) {
			response.contentType(AcpHttpReply.EVENT_STREAM);
			response.body(new RawBody(stream));
			response.bodyWriter(WRITER);
		}
		else if (reply instanceof AcpHttpReply.Body body) {
			response.contentType(body.contentType() + "; charset=utf-8");
			response.body(new RawBody(body));
			response.bodyWriter(WRITER);
		}
		return response;
	}

	/**
	 * The body of a reply, to write as it is: an {@link AcpHttpReply.Body}'s bytes, or an
	 * {@link AcpHttpReply.EventStream}'s frames.
	 * @param reply the reply
	 */
	record RawBody(AcpHttpReply reply) {
	}

	/**
	 * Writes a {@link RawBody} as it is, a stream of frames as a streaming body. A bean, producing
	 * any media type, so that Micronaut chooses it for {@link AcpHttpController}'s routes, whose
	 * body type is {@link RawBody}; it is set on each response as well, for a response no route
	 * made, such as a refused WebSocket handshake.
	 */
	@Singleton
	@Produces(MediaType.ALL)
	@Requires(classes = { Controller.class, ServerWebSocket.class })
	static final class RawWriter implements ResponseBodyWriter<RawBody> {

		@Override
		public CloseableByteBody writePiece(ByteBodyFactory bodyFactory, HttpRequest<?> request,
				HttpResponse<?> response, Argument<RawBody> type, MediaType mediaType, RawBody object) {
			AcpHttpReply reply = object.reply();
			if (reply instanceof AcpHttpReply.EventStream stream) {
				ReadBufferFactory buffers = bodyFactory.readBufferFactory();
				Flux<SseFrame> frames = stream.frames();
				return bodyFactory.adapt(frames.map(frame -> buffers.adapt(frame.encode())));
			}
			return bodyFactory.adapt(bytes(reply));
		}

		@Override
		public void writeTo(Argument<RawBody> type, MediaType mediaType, RawBody object, MutableHeaders outgoingHeaders,
				OutputStream outputStream) throws CodecException {
			AcpHttpReply reply = object.reply();
			if (reply instanceof AcpHttpReply.EventStream) {
				throw new CodecException("An ACP event stream is written only as a streaming response");
			}
			try {
				outputStream.write(bytes(reply));
			}
			catch (IOException ex) {
				throw new CodecException("Writing the ACP response failed: " + ex.getMessage(), ex);
			}
		}

		@Override
		public boolean isBlocking() {
			return false;
		}

		private static byte[] bytes(AcpHttpReply reply) {
			return (reply instanceof AcpHttpReply.Body body) ? body.bodyBytes() : new byte[0];
		}

	}

}
