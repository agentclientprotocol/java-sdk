/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.util.Arrays;
import java.util.Locale;

import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.http.server.AcpWsHandshake;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.websocket.annotation.ServerWebSocket;
import org.reactivestreams.Publisher;

/**
 * Serves GET on the ACP path: an SSE stream, or the WebSocket handshake. Micronaut routes every GET
 * on the path to {@link AcpWebSocket}, whose route a controller GET on the same path would make
 * ambiguous, so the GETs that are not upgrades are answered here, in the filter chain, instead of
 * by {@link AcpHttpController}.
 *
 * <p>It runs after {@code micronaut-security}'s filter (the {@code SECURITY} phase), so an
 * unauthenticated or forbidden request never reaches it, and the endpoint receives the principal.
 * A GET that is not an upgrade goes to {@link AcpHttpEndpoint#handle}, and its reply, such as the
 * SSE stream, is written as it is. An upgrade goes to {@link AcpHttpEndpoint#webSocketHandshake}:
 * a refusal (403 for a foreign {@code Origin}, 503 during shutdown) is written as an HTTP response
 * instead of the upgrade; an acceptance is left on the request for {@link AcpWebSocket} to open, and
 * its headers, such as {@code Acp-Connection-Id}, go on the upgrade response. Every other request
 * passes untouched.
 */
@Filter(Filter.MATCH_ALL_PATTERN)
@Requires(classes = { Controller.class, ServerWebSocket.class })
@Requires(property = AcpAgentConfiguration.PREFIX + ".enabled", notEquals = StringUtils.FALSE)
@Requires(property = AcpHttpController.TYPE, pattern = AcpHttpController.SERVES_HTTP)
final class AcpGetFilter implements HttpServerFilter {

	/** The request attribute that carries the accepted handshake to {@link AcpWebSocket}. */
	static final String ACCEPTED = AcpGetFilter.class.getName() + ".accepted";

	private final AcpAgentRuntime runtime;

	private final String path;

	AcpGetFilter(AcpAgentRuntime runtime, AcpAgentConfiguration config) {
		this.runtime = runtime;
		this.path = AcpEndpointHost.path(config.getTransport().getHttp().getPath());
	}

	@Override
	public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
		HttpMethod method = request.getMethod();
		if ((method != HttpMethod.GET && method != HttpMethod.HEAD) || !onPath(request.getPath())) {
			return chain.proceed(request);
		}
		AcpEndpointHost host = runtime.endpointHost();
		AcpHttpEndpoint endpoint = (host != null) ? host.endpoint() : null;
		MicronautExchange exchange = new MicronautExchange(request);
		if (host == null || endpoint == null || !isUpgrade(request)) {
			return AcpReplies.answer(host, request, served -> served.handle(exchange)).map(response -> response);
		}
		AcpWsHandshake handshake = endpoint.webSocketHandshake(exchange);
		if (handshake instanceof AcpWsHandshake.Refused refused) {
			MutableHttpResponse<?> refusal = AcpReplies.toResponse(refused.reply());
			return Publishers.just(refusal);
		}
		AcpWsHandshake.Accepted accepted = (AcpWsHandshake.Accepted) handshake;
		request.setAttribute(ACCEPTED, accepted);
		// The same response object must come back: Micronaut upgrades only when it does.
		return Publishers.map(chain.proceed(request), response -> {
			accepted.headers().forEach(response::header);
			return response;
		});
	}

	@Override
	public int getOrder() {
		return ServerFilterPhase.SECURITY.after();
	}

	private boolean onPath(String requestPath) {
		return requestPath.equals(path) || requestPath.equals(path + "/");
	}

	/**
	 * Whether Micronaut upgrades the request, by its own test: {@code Connection: upgrade} and
	 * {@code Upgrade: websocket}. Any other GET is an ordinary request, here for an SSE stream.
	 */
	static boolean isUpgrade(HttpRequest<?> request) {
		HttpHeaders headers = request.getHeaders();
		boolean connectionUpgrade = headers.getAll(HttpHeaders.CONNECTION)
			.stream()
			.flatMap(value -> Arrays.stream(value.split(",")))
			.anyMatch(token -> token.trim().equalsIgnoreCase(HttpHeaders.UPGRADE));
		String upgrade = headers.get(HttpHeaders.UPGRADE);
		return connectionUpgrade && upgrade != null && upgrade.trim().toLowerCase(Locale.ROOT).equals("websocket");
	}

}
