/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.io.ByteArrayOutputStream;
import java.security.Principal;

import com.agentclientprotocol.sdk.http.server.AcpHttpExchange;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.ServerHttpRequest;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A Micronaut request as the ACP endpoint sees it. The body is read without blocking the event
 * loop, and no further than one chunk past the endpoint's limit; Micronaut's
 * {@code micronaut.server.max-request-size} bounds what the server reads in any case. The
 * principal is the one Micronaut's security put on the request
 * ({@code HttpRequest.getUserPrincipal()}), or null.
 */
final class MicronautExchange implements AcpHttpExchange {

	private final HttpRequest<?> request;

	MicronautExchange(HttpRequest<?> request) {
		this.request = request;
	}

	@Override
	public String method() {
		return request.getMethodName();
	}

	@Override
	public @Nullable String header(String name) {
		return request.getHeaders().get(name);
	}

	@Override
	public Mono<byte[]> body(long maxBytes) {
		if (!(request instanceof ServerHttpRequest<?> server)) {
			return Mono.just(new byte[0]);
		}
		// The request owns its body: split it before consuming, as Micronaut asks. The chunks
		// arrive on the event loop as Micronaut reads them; reading stops past maxBytes.
		return Mono.defer(() -> {
			ByteArrayOutputStream read = new ByteArrayOutputStream();
			return Flux.from(server.byteBody().split().toByteArrayPublisher())
				.takeUntil(chunk -> {
					read.writeBytes(chunk);
					return read.size() > maxBytes;
				})
				.then(Mono.fromSupplier(read::toByteArray));
		});
	}

	@Override
	public @Nullable Principal principal() {
		return request.getUserPrincipal().orElse(null);
	}

}
