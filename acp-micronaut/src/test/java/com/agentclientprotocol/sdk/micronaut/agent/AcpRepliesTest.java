/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.agentclientprotocol.sdk.http.server.AcpHttpReply;
import com.agentclientprotocol.sdk.http.server.SseFrame;
import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.simple.SimpleHttpHeaders;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AcpReplies}: the endpoint's replies become responses as they are, no endpoint is 404, a
 * failure (which the endpoint rules out) is 500, and an event stream is written only streaming.
 */
class AcpRepliesTest {

	private static final Argument<AcpReplies.RawBody> RAW = Argument.of(AcpReplies.RawBody.class);

	@Test
	void withoutAnEndpointThePathIsNotFound() {
		MutableHttpResponse<AcpReplies.RawBody> response = AcpReplies.answer(null, endpoint -> Mono.empty()).block();
		assertThat(response).isNotNull();
		assertThat(response.code()).isEqualTo(404);
	}

	@Test
	void aFailureIsAnsweredWith500() {
		MutableHttpResponse<AcpReplies.RawBody> response = AcpReplies
			.answer(new AcpEndpointHostTest.FakeEndpoint(Mono.empty()), endpoint -> Mono.error(new IllegalStateException("boom")))
			.block();
		assertThat(response).isNotNull();
		assertThat(response.code()).isEqualTo(500);
	}

	@Test
	void aBodyIsWrittenAsItIsAndAStreamOnlyStreaming() {
		AcpReplies.RawWriter writer = new AcpReplies.RawWriter();
		assertThat(writer.isBlocking()).isFalse();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		writer.writeTo(RAW, MediaType.APPLICATION_JSON_TYPE,
				new AcpReplies.RawBody(new AcpHttpReply.Body(200, Map.of(), "application/json", "{\"a\":1}")),
				new SimpleHttpHeaders(), out);
		assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("{\"a\":1}");

		out.reset();
		writer.writeTo(RAW, MediaType.ALL_TYPE, new AcpReplies.RawBody(new AcpHttpReply.Empty(202, Map.of())),
				new SimpleHttpHeaders(), out);
		assertThat(out.size()).isZero();

		AcpReplies.RawBody stream = new AcpReplies.RawBody(
				new AcpHttpReply.EventStream(Map.of(), Flux.just(SseFrame.comment("hi"))));
		assertThatThrownBy(() -> writer.writeTo(RAW, MediaType.TEXT_EVENT_STREAM_TYPE, stream, new SimpleHttpHeaders(),
				new ByteArrayOutputStream()))
			.isInstanceOf(CodecException.class);
	}

	@Test
	void anEmptyReplyHasItsStatusAndHeadersOnly() {
		MutableHttpResponse<AcpReplies.RawBody> response = AcpReplies
			.toResponse(new AcpHttpReply.Empty(405, Map.of("Allow", "GET, POST, DELETE")));
		assertThat(response.code()).isEqualTo(405);
		assertThat(response.getHeaders().get("Allow")).isEqualTo("GET, POST, DELETE");
		assertThat(response.getBody()).isEmpty();
	}

}
