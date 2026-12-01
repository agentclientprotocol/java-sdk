/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Patch;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.annotation.Put;
import io.micronaut.websocket.annotation.ServerWebSocket;
import reactor.core.publisher.Mono;

/**
 * The ACP Streamable HTTP endpoint on Micronaut's own HTTP server: a controller at
 * {@code acp.agent.transport.http.path} ({@code /acp} by default) that hands each POST and DELETE
 * (and PUT and PATCH, which the endpoint refuses with 405) to the framework-neutral
 * {@link AcpHttpEndpoint} of {@link AcpAgentRuntime}, and writes its reply as it is. A GET on the
 * path, an SSE stream or a WebSocket upgrade, is {@link AcpGetFilter}'s.
 *
 * <p>Being ordinary routes, these run behind Micronaut's filters: {@code micronaut-security}
 * authenticates and authorizes the request first, and the endpoint receives the principal. They
 * consume and produce any media type, so the endpoint, not Micronaut's content negotiation, answers
 * a wrong {@code Content-Type} or {@code Accept}. They return at once and run on the event loop
 * ({@code @NonBlocking}); the agent's work runs on the SDK's own schedulers. The module adds the
 * controller when {@code acp.agent.transport.type} is {@code http} or {@code websocket}; an
 * application does not use it directly.
 */
@Controller(AcpHttpController.PATH)
@Consumes(MediaType.ALL)
@Produces(MediaType.ALL)
@Requires(classes = { Controller.class, ServerWebSocket.class })
@Requires(property = AcpAgentConfiguration.PREFIX + ".enabled", notEquals = StringUtils.FALSE)
@Requires(property = AcpHttpController.TYPE, pattern = AcpHttpController.SERVES_HTTP)
final class AcpHttpController {

	/** The agent's transport type property. */
	static final String TYPE = AcpAgentConfiguration.PREFIX + ".transport.type";

	/** The transport types served on Micronaut's server: http and websocket, in any case. */
	static final String SERVES_HTTP = "(?i)\\s*(http|websocket)\\s*";

	/** The configured path, {@code acp.agent.transport.http.path}, as a route placeholder. */
	static final String PATH = "${" + AcpAgentConfiguration.PREFIX + ".transport.http.path:"
			+ AcpAgentSettings.DEFAULT_PATH + "}";

	private final AcpAgentRuntime runtime;

	AcpHttpController(AcpAgentRuntime runtime) {
		this.runtime = runtime;
	}

	@Post
	@NonBlocking
	Mono<HttpResponse<AcpReplies.RawBody>> post(HttpRequest<?> request) {
		return handle(request);
	}

	@Delete
	@NonBlocking
	Mono<HttpResponse<AcpReplies.RawBody>> delete(HttpRequest<?> request) {
		return handle(request);
	}

	@Put
	@NonBlocking
	Mono<HttpResponse<AcpReplies.RawBody>> put(HttpRequest<?> request) {
		return handle(request);
	}

	@Patch
	@NonBlocking
	Mono<HttpResponse<AcpReplies.RawBody>> patch(HttpRequest<?> request) {
		return handle(request);
	}

	private Mono<HttpResponse<AcpReplies.RawBody>> handle(HttpRequest<?> request) {
		return AcpReplies.answer(runtime.endpointHost(), request,
				endpoint -> endpoint.handle(new MicronautExchange(request)))
			.map(response -> response);
	}

}
