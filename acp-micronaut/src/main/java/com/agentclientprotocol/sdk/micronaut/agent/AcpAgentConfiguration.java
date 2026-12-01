/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import com.agentclientprotocol.sdk.integration.AcpTransportType;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.convert.format.ReadableBytes;
import org.jspecify.annotations.Nullable;

/**
 * The {@code acp.agent.*} configuration properties: how the application's {@code @AcpAgent} bean is
 * served. They choose the transport (stdio by default, or Streamable HTTP and WebSocket on
 * Micronaut's own HTTP server), and set the agent's timeouts and the endpoint's path and limits. {@link AcpAgentRuntime} reads
 * them when the application context starts. Every property has a default, so an application that
 * declares an {@code @AcpAgent} bean and nothing else serves it over stdio.
 *
 * <pre>
 * acp.agent.enabled                      true
 * acp.agent.request-timeout              60s     agent-to-client requests
 * acp.agent.user-response-timeout        (unset) the request timeout; permission and elicitation
 * acp.agent.cancel-grace-period          60s     after session/cancel, then answer "cancelled"
 * acp.agent.max-prompt-duration          0s      none; else answer -32800 after it
 * acp.agent.shutdown-on-transport-end    true    close the context when stdio input ends
 * acp.agent.shutdown-timeout             10s     closing waits this long for a stdio agent
 * acp.agent.transport.type               stdio   stdio | http | websocket
 * acp.agent.transport.http.allowed-origins (none) browser origins accepted besides loopback
 * acp.agent.transport.http.path          /acp
 * acp.agent.transport.http.max-post-body-size, keep-alive-interval, mailbox-capacity,
 *     max-pending-sse-events, max-web-socket-pending-frames, max-provisional-sessions,
 *     shutdown-timeout   (unset: the SDK defaults)
 * </pre>
 *
 * <p>Durations take Micronaut's forms, such as {@code 30s} or {@code 500ms}; a size is a number of
 * bytes or an amount such as {@code 4MB}. A value the SDK refuses, such as a negative duration,
 * binds, then fails the startup when the agent is built. The properties map onto
 * {@link AcpAgentSettings}, the framework-neutral settings the Spring Boot and Quarkus integrations
 * fill from their own keys, so each one means the same there; the timeouts end up on the annotated
 * agent's builder, {@link com.agentclientprotocol.sdk.agent.support.AcpAgentSupport.Builder}. The
 * module's README walks through an agent and its settings.
 */
@ConfigurationProperties(AcpAgentConfiguration.PREFIX)
public class AcpAgentConfiguration {

	/** The prefix of the agent's settings. */
	public static final String PREFIX = "acp.agent";

	/**
	 * The default of {@code acp.agent.shutdown-timeout}, 10 seconds: as long as the SDK's own
	 * graceful close of an agent takes at most.
	 */
	public static final Duration DEFAULT_SHUTDOWN_TIMEOUT = Duration.ofSeconds(10);

	private boolean enabled = true;

	private Duration requestTimeout = Duration.ofSeconds(60);

	private @Nullable Duration userResponseTimeout;

	private Duration cancelGracePeriod = Duration.ofSeconds(60);

	private Duration maxPromptDuration = Duration.ZERO;

	private boolean shutdownOnTransportEnd = true;

	private Duration shutdownTimeout = DEFAULT_SHUTDOWN_TIMEOUT;

	private Transport transport = new Transport();

	/**
	 * Returns whether the application's {@code @AcpAgent} bean is served
	 * ({@code acp.agent.enabled}). Default {@code true}. With {@code false} there is no
	 * {@link AcpAgentRuntime} bean, so no agent is started. Maps to
	 * {@link AcpAgentSettings#enabled()}.
	 * @return whether the agent is served
	 */
	public boolean isEnabled() {
		return enabled;
	}

	/**
	 * Sets whether to serve the application's @AcpAgent bean; default true.
	 * @param enabled whether the agent is served
	 */
	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	/**
	 * Returns how long a request the agent sends to the client, such as a permission request or a
	 * file read, waits for its answer ({@code acp.agent.request-timeout}). Default 60 seconds, the
	 * SDK's default. Maps to {@code AcpAgentSupport.Builder.requestTimeout}.
	 * @return the request timeout
	 */
	public Duration getRequestTimeout() {
		return requestTimeout;
	}

	/**
	 * Sets how long a request the agent sends to the client waits for its answer; default 60
	 * seconds.
	 * @param requestTimeout the request timeout
	 */
	public void setRequestTimeout(Duration requestTimeout) {
		this.requestTimeout = requestTimeout;
	}

	/**
	 * Returns how long a request the agent sends to the client that waits for the user, a
	 * permission request or an elicitation, waits for its answer
	 * ({@code acp.agent.user-response-timeout}). A person may take minutes, while a file read should
	 * fail fast, so this is separate from {@link #getRequestTimeout()}. Default: unset, the SDK's
	 * default, which is the request timeout; zero turns the limit off. Maps to
	 * {@code AcpAgentSupport.Builder.userResponseTimeout}.
	 * @return the user response timeout, or {@code null} when unset
	 */
	public @Nullable Duration getUserResponseTimeout() {
		return userResponseTimeout;
	}

	/**
	 * Sets how long a permission or elicitation request waits for the user's answer; unset, the
	 * request timeout applies, and zero means no limit.
	 * @param userResponseTimeout the user response timeout; zero for none, null for the request
	 * timeout
	 */
	public void setUserResponseTimeout(@Nullable Duration userResponseTimeout) {
		this.userResponseTimeout = userResponseTimeout;
	}

	/**
	 * Returns how long a {@code @Prompt} method has to return after the client sends
	 * {@code session/cancel} ({@code acp.agent.cancel-grace-period}). When it passes, the agent
	 * answers the prompt with stop reason {@code cancelled} itself and interrupts the method's
	 * thread. Default 60 seconds, the SDK's default; zero turns the limit off. Maps to
	 * {@code AcpAgentSupport.Builder.cancelGracePeriod}.
	 * @return the cancel grace period
	 */
	public Duration getCancelGracePeriod() {
		return cancelGracePeriod;
	}

	/**
	 * Sets how long a @Prompt method has to return after session/cancel; default 60 seconds, zero
	 * for no limit.
	 * @param cancelGracePeriod the cancel grace period; zero for none, not negative
	 */
	public void setCancelGracePeriod(Duration cancelGracePeriod) {
		this.cancelGracePeriod = cancelGracePeriod;
	}

	/**
	 * Returns how long a prompt turn may run before the agent answers it with error {@code -32800}
	 * (request cancelled) ({@code acp.agent.max-prompt-duration}). Default zero, the SDK's default:
	 * no limit. Maps to {@code AcpAgentSupport.Builder.maxPromptDuration}.
	 * @return the maximum prompt duration
	 */
	public Duration getMaxPromptDuration() {
		return maxPromptDuration;
	}

	/**
	 * Sets how long a prompt turn may run before the agent answers it with error -32800; default
	 * zero, no limit.
	 * @param maxPromptDuration the maximum prompt duration; zero for none, not negative
	 */
	public void setMaxPromptDuration(Duration maxPromptDuration) {
		this.maxPromptDuration = maxPromptDuration;
	}

	/**
	 * Returns whether the application context closes when the agent's transport ends on its own
	 * ({@code acp.agent.shutdown-on-transport-end}): for stdio, when the client closes the agent's
	 * standard input and every answer has been written. Default {@code true}, so the process exits
	 * with its client. It applies to a stdio transport only, never to the in-process transport,
	 * another {@code AcpAgentTransport} bean of the application's own, or HTTP. Maps to
	 * {@link AcpAgentSettings#shutdownOnTransportEnd()}.
	 * @return whether the context closes at transport end
	 */
	public boolean isShutdownOnTransportEnd() {
		return shutdownOnTransportEnd;
	}

	/**
	 * Sets whether to close the application context when the stdio transport ends on its own;
	 * default true.
	 * @param shutdownOnTransportEnd whether to close the context at transport end
	 */
	public void setShutdownOnTransportEnd(boolean shutdownOnTransportEnd) {
		this.shutdownOnTransportEnd = shutdownOnTransportEnd;
	}

	/**
	 * Returns how long closing the application context waits for a stdio agent to close
	 * gracefully, answering or cancelling what is in flight, before it closes the agent at once
	 * ({@code acp.agent.shutdown-timeout}). Default 10 seconds
	 * ({@link #DEFAULT_SHUTDOWN_TIMEOUT}), as long as the SDK's graceful close takes at most, so a
	 * longer value changes nothing. It applies to a single transport (stdio, or an
	 * {@code AcpAgentTransport} bean of the application's own); the HTTP endpoint has its own,
	 * {@code acp.agent.transport.http.shutdown-timeout}. Spring Boot and Quarkus have no such
	 * property: they wait at most 30 seconds.
	 * @return the shutdown timeout
	 */
	public Duration getShutdownTimeout() {
		return shutdownTimeout;
	}

	/**
	 * Sets how long closing waits for a stdio agent to close gracefully; default 10 seconds.
	 * @param shutdownTimeout the timeout; zero closes the agent at once
	 */
	public void setShutdownTimeout(Duration shutdownTimeout) {
		this.shutdownTimeout = shutdownTimeout;
	}

	/**
	 * Returns the transport properties, {@code acp.agent.transport.*}.
	 * @return the transport properties
	 */
	public Transport getTransport() {
		return transport;
	}

	/**
	 * Replaces the transport properties.
	 * @param transport the transport properties
	 */
	public void setTransport(Transport transport) {
		this.transport = transport;
	}

	/**
	 * Returns these properties as the SDK's framework-neutral {@link AcpAgentSettings}, which
	 * {@link AcpAgentRuntime} passes to {@code acp-integration}. An endpoint limit left unset stays
	 * unset ({@code null}), so the SDK applies its default. Each call builds new settings from the
	 * current values.
	 * @return the settings
	 */
	public AcpAgentSettings toSettings() {
		Transport.Http http = transport.getHttp();
		return AcpAgentSettings.builder()
			.enabled(enabled)
			.requestTimeout(requestTimeout)
			.userResponseTimeout(userResponseTimeout)
			.cancelGracePeriod(cancelGracePeriod)
			.maxPromptDuration(maxPromptDuration)
			.shutdownOnTransportEnd(shutdownOnTransportEnd)
			.transport(transport.getType())
			.path(http.getPath())
			.maxPostBodyBytes(http.getMaxPostBodySize())
			.keepAliveInterval(http.getKeepAliveInterval())
			.mailboxCapacity(http.getMailboxCapacity())
			.maxPendingSseEvents(http.getMaxPendingSseEvents())
			.maxWebSocketPendingFrames(http.getMaxWebSocketPendingFrames())
			.maxProvisionalSessions(http.getMaxProvisionalSessions())
			.shutdownTimeout(http.getShutdownTimeout())
			.webSocketIdleTimeout(http.getWebSocketIdleTimeout())
			.initializeTimeout(http.getInitializeTimeout())
			.allowedOrigins(http.getAllowedOrigins())
			.build();
	}

	/**
	 * The {@code acp.agent.transport.*} properties: which transport serves the agent, and the
	 * Streamable HTTP endpoint's settings ({@link Http}).
	 */
	@ConfigurationProperties("transport")
	public static class Transport {

		private AcpTransportType type = AcpTransportType.STDIO;

		private Http http = new Http();

		/**
		 * Returns the transport ({@code acp.agent.transport.type}). Maps to
		 * {@link AcpAgentSettings#transport()}.
		 * <ul>
		 * <li>{@code stdio} (the default): the agent reads standard input and writes standard
		 * output. An application bean of type {@code AcpAgentTransport} is used instead of
		 * stdio.</li>
		 * <li>{@code http}: Streamable HTTP on Micronaut's own HTTP server, which also accepts
		 * WebSocket upgrades on the same path. It needs Micronaut's HTTP server and WebSocket
		 * API ({@code micronaut-http-server-netty} and {@code micronaut-websocket}); without
		 * them the startup fails naming the modules.</li>
		 * <li>{@code websocket}: the same as {@code http}.</li>
		 * <li>{@code in-process}: in the application's own JVM, to its own {@code AcpSyncClient},
		 * initialized once the agent has started.</li>
		 * </ul>
		 * The value is read in any case, such as {@code http} or {@code Http}.
		 * @return the transport type
		 */
		public AcpTransportType getType() {
			return type;
		}

		/**
		 * Sets the transport: stdio (the default), http or websocket.
		 * @param type the transport type
		 */
		public void setType(AcpTransportType type) {
			this.type = type;
		}

		/**
		 * Returns the Streamable HTTP endpoint's properties, {@code acp.agent.transport.http.*}.
		 * @return the HTTP properties
		 */
		public Http getHttp() {
			return http;
		}

		/**
		 * Replaces the Streamable HTTP endpoint's properties.
		 * @param http the HTTP properties
		 */
		public void setHttp(Http http) {
			this.http = http;
		}

		/**
		 * The {@code acp.agent.transport.http.*} properties: the Streamable HTTP endpoint that
		 * serves the agent when {@code acp.agent.transport.type} is {@code http} or
		 * {@code websocket}. It is a route of Micronaut's own HTTP server, on the server's port
		 * ({@code micronaut.server.port}) and behind its filters, so {@code micronaut-security},
		 * CORS, TLS and metrics apply to it as to any route. It serves Streamable HTTP and
		 * WebSocket upgrades on {@code path}, with one agent per connection.
		 *
		 * <p>The limits bound every buffer the endpoint keeps for a client. Each one left unset
		 * keeps the SDK's default, which its getter names; together they map to
		 * {@code StreamableHttpAcpAgentTransportOptions}, the endpoint's options. Micronaut's own
		 * server limits apply first: {@code micronaut.server.max-request-size} (10 MB by default)
		 * bounds a POST body, and its idle timeouts close an idle connection.
		 */
		@ConfigurationProperties("http")
		public static class Http {

			private List<String> allowedOrigins = new ArrayList<>();

			private String path = AcpAgentSettings.DEFAULT_PATH;

			private @Nullable Long maxPostBodySize;

			private @Nullable Duration keepAliveInterval;

			private @Nullable Integer mailboxCapacity;

			private @Nullable Integer maxPendingSseEvents;

			private @Nullable Integer maxWebSocketPendingFrames;

			private @Nullable Integer maxProvisionalSessions;

			private @Nullable Duration shutdownTimeout;

			private @Nullable Duration webSocketIdleTimeout;

			private @Nullable Duration initializeTimeout;


			/**
			 * Returns the browser origins the endpoint accepts besides the loopback ones
			 * ({@code acp.agent.transport.http.allowed-origins}), such as
			 * {@code https://app.example.com}, or {@code *} for any. A request without an
			 * {@code Origin} header, or from {@code http(s)://localhost}, {@code 127.0.0.1} or
			 * {@code [::1]} on any port, is always accepted; any other origin is answered 403, over
			 * HTTP and on the WebSocket handshake. Default empty. Maps to
			 * {@link AcpAgentSettings.Http#allowedOrigins()}.
			 * @return the origins
			 */
			public List<String> getAllowedOrigins() {
				return allowedOrigins;
			}

			/**
			 * Sets the browser origins accepted besides the loopback ones; see
			 * {@link #getAllowedOrigins()}.
			 * @param allowedOrigins the origins
			 */
			public void setAllowedOrigins(List<String> allowedOrigins) {
				this.allowedOrigins = allowedOrigins;
			}

			/**
			 * Returns the endpoint's path ({@code acp.agent.transport.http.path}). Default
			 * {@value AcpAgentSettings#DEFAULT_PATH}. Maps to {@link AcpAgentSettings.Http#path()}.
			 * @return the path
			 */
			public String getPath() {
				return path;
			}

			/**
			 * Sets the endpoint path; default /acp.
			 * @param path the endpoint path
			 */
			public void setPath(String path) {
				this.path = path;
			}

			/**
			 * Returns the largest message accepted from a client, in bytes
			 * ({@code acp.agent.transport.http.max-post-body-size}). A larger POST body is answered
			 * 413, and a larger WebSocket text message closes the connection. Default: unset, which
			 * keeps the SDK's default of 16 MB. Micronaut's own limits apply first: a POST body
			 * larger than {@code micronaut.server.max-request-size} (10 MB by default) is refused
			 * by Micronaut, and a WebSocket message larger than 16 MB closes the socket with 1009
			 * whatever this says. Maps to the transport option {@code maxPostBodyBytes}.
			 * @return the size, or {@code null} for the SDK's default
			 */
			public @Nullable Long getMaxPostBodySize() {
				return maxPostBodySize;
			}

			/**
			 * Sets the largest inbound message, a POST body or WebSocket text message, such as 4MB;
			 * unset keeps the SDK default, 16MB.
			 * @param maxPostBodySize the largest inbound message, in bytes or as an amount such as
			 * {@code 4MB}; positive
			 */
			public void setMaxPostBodySize(@ReadableBytes @Nullable Long maxPostBodySize) {
				this.maxPostBodySize = maxPostBodySize;
			}

			/**
			 * Returns the interval between keep-alive comments on open SSE streams, which stop
			 * proxies from cutting idle streams
			 * ({@code acp.agent.transport.http.keep-alive-interval}). Zero turns them off. Default:
			 * unset, which keeps the SDK's default of 15 seconds. Maps to the transport option
			 * {@code keepAliveInterval}.
			 * @return the interval, or {@code null} for the SDK's default
			 */
			public @Nullable Duration getKeepAliveInterval() {
				return keepAliveInterval;
			}

			/**
			 * Sets the interval between SSE keep-alive comments; zero disables them, unset keeps
			 * the SDK default, 15 seconds.
			 * @param keepAliveInterval the interval; zero for none, not negative
			 */
			public void setKeepAliveInterval(@Nullable Duration keepAliveInterval) {
				this.keepAliveInterval = keepAliveInterval;
			}

			/**
			 * Returns how many events one SSE stream keeps unsent while no client is reading it, to
			 * send when the client reconnects ({@code acp.agent.transport.http.mailbox-capacity}).
			 * One more closes the connection. Default: unset, which keeps the SDK's default of
			 * 1024. Maps to the transport option {@code mailboxCapacity}.
			 * @return the capacity, or {@code null} for the SDK's default
			 */
			public @Nullable Integer getMailboxCapacity() {
				return mailboxCapacity;
			}

			/**
			 * Sets the events retained per outbound stream while no subscriber is attached; unset
			 * keeps the SDK default, 1024.
			 * @param mailboxCapacity the event count; positive
			 */
			public void setMailboxCapacity(@Nullable Integer mailboxCapacity) {
				this.mailboxCapacity = mailboxCapacity;
			}

			/**
			 * Returns how many events are queued for a client that is reading an SSE stream
			 * ({@code acp.agent.transport.http.max-pending-sse-events}). One more detaches that
			 * client and keeps the events for its next GET. Default: unset, which keeps the SDK's
			 * default of 1024. Maps to the transport option {@code maxPendingSseEvents}.
			 * @return the limit, or {@code null} for the SDK's default
			 */
			public @Nullable Integer getMaxPendingSseEvents() {
				return maxPendingSseEvents;
			}

			/**
			 * Sets the events queued for one attached SSE subscriber before it is detached; unset
			 * keeps the SDK default, 1024.
			 * @param maxPendingSseEvents the event count; positive
			 */
			public void setMaxPendingSseEvents(@Nullable Integer maxPendingSseEvents) {
				this.maxPendingSseEvents = maxPendingSseEvents;
			}

			/**
			 * Returns how many frames are queued for one WebSocket connection
			 * ({@code acp.agent.transport.http.max-web-socket-pending-frames}). One more closes the
			 * connection. Default: unset, which keeps the SDK's default of 1024. Maps to the
			 * transport option {@code maxWebSocketPendingFrames}.
			 * @return the limit, or {@code null} for the SDK's default
			 */
			public @Nullable Integer getMaxWebSocketPendingFrames() {
				return maxWebSocketPendingFrames;
			}

			/**
			 * Sets the frames queued for one WebSocket connection before it is closed; unset keeps
			 * the SDK default, 1024.
			 * @param maxWebSocketPendingFrames the frame count; positive
			 */
			public void setMaxWebSocketPendingFrames(@Nullable Integer maxWebSocketPendingFrames) {
				this.maxWebSocketPendingFrames = maxWebSocketPendingFrames;
			}

			/**
			 * Returns how many session streams a connection may open before the agent knows the
			 * session, as a client does before {@code session/load}
			 * ({@code acp.agent.transport.http.max-provisional-sessions}). A further one is
			 * refused. Default: unset, which keeps the SDK's default of 64. Maps to the transport
			 * option {@code maxProvisionalSessions}.
			 * @return the limit, or {@code null} for the SDK's default
			 */
			public @Nullable Integer getMaxProvisionalSessions() {
				return maxProvisionalSessions;
			}

			/**
			 * Sets the session streams a connection may open before the session is known; unset
			 * keeps the SDK default, 64.
			 * @param maxProvisionalSessions the stream count; positive
			 */
			public void setMaxProvisionalSessions(@Nullable Integer maxProvisionalSessions) {
				this.maxProvisionalSessions = maxProvisionalSessions;
			}

			/**
			 * Returns how long closing the endpoint waits for its connections' agents to close
			 * before it closes the rest at once
			 * ({@code acp.agent.transport.http.shutdown-timeout}). Default: unset, which keeps the
			 * SDK's default of 5 seconds. Closing the application context waits for the endpoint at
			 * most this long plus 5 seconds. Only the endpoint reads it: a stdio agent's close is
			 * bounded by {@code acp.agent.shutdown-timeout}. Maps to the transport option
			 * {@code shutdownTimeout}.
			 * @return the timeout, or {@code null} for the SDK's default
			 */
			public @Nullable Duration getShutdownTimeout() {
				return shutdownTimeout;
			}

			/**
			 * Sets how long closing the endpoint waits for its connections to close gracefully;
			 * unset keeps the SDK default, 5 seconds.
			 * @param shutdownTimeout the timeout; positive
			 */
			public void setShutdownTimeout(@Nullable Duration shutdownTimeout) {
				this.shutdownTimeout = shutdownTimeout;
			}

			/**
			 * Returns how long a WebSocket connection may pass no frame in either direction before
			 * the endpoint closes it with 1001
			 * ({@code acp.agent.transport.http.web-socket-idle-timeout}). Default: unset, which
			 * keeps the SDK's default of 30 minutes. Micronaut closes a WebSocket with 1001 itself
			 * when it has read or written nothing for {@code micronaut.server.read-idle-timeout},
			 * {@code write-idle-timeout} or {@code idle-timeout} (5 minutes each by default); raise
			 * those for a longer idle WebSocket. Maps to the transport option
			 * {@code webSocketIdleTimeout}.
			 * @return the timeout, or {@code null} for the SDK's default
			 */
			public @Nullable Duration getWebSocketIdleTimeout() {
				return webSocketIdleTimeout;
			}

			/**
			 * Sets how long a WebSocket connection may stay idle; unset keeps the SDK default, 30
			 * minutes.
			 * @param webSocketIdleTimeout the timeout; positive
			 */
			public void setWebSocketIdleTimeout(@Nullable Duration webSocketIdleTimeout) {
				this.webSocketIdleTimeout = webSocketIdleTimeout;
			}

			/**
			 * Returns how long a connection has to complete {@code initialize}: a WebSocket that
			 * has not sent it is closed with 1008, and a POST {@code initialize} the agent has not
			 * answered is answered 500 ({@code acp.agent.transport.http.initialize-timeout}).
			 * Default: unset, which keeps the SDK's default of 30 seconds. Maps to the transport
			 * option {@code initializeTimeout}.
			 * @return the timeout, or {@code null} for the SDK's default
			 */
			public @Nullable Duration getInitializeTimeout() {
				return initializeTimeout;
			}

			/**
			 * Sets how long a connection has to complete {@code initialize}; unset keeps the SDK
			 * default, 30 seconds.
			 * @param initializeTimeout the timeout; positive
			 */
			public void setInitializeTimeout(@Nullable Duration initializeTimeout) {
				this.initializeTimeout = initializeTimeout;
			}

		}

	}

}
