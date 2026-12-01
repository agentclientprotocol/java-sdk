/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.integration;

import java.util.concurrent.Executor;

import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransport;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransportOptions;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpServlet;
import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.util.VirtualThreads;

/**
 * Creates the SDK's Streamable HTTP endpoints, which come from the optional
 * {@code acp-streamable-http-jetty} module: the SDK's own {@link #listener listener}, for a
 * framework without a Servlet container, or its {@link #servlet servlet}, for one with. Both
 * serve one agent per connection from an {@code AcpAgentFactory} that
 * {@link AcpAgents#builder} builds with {@code buildFactory()}, and both apply the endpoint
 * limits of {@link AcpAgentSettings}.
 *
 * <p>The optional module's types appear only here, in {@link AcpListenerHost} and
 * {@link AcpServletHost}, and in {@link AcpAgentSettings#toOptions(boolean)}, so a framework
 * without the module can load the rest of the package. Use them only when the agent is served
 * over HTTP, and call {@link #isListenerAvailable()} before {@link #listener} to report a
 * missing module in the framework's own words.
 */
public final class AcpListeners {

	/** The coordinates named when the listener is missing. */
	static final String MODULE = "com.agentclientprotocol:acp-streamable-http-jetty";

	private static final String LISTENER_CLASS = "com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransport";

	private static final String JETTY_SERVER_CLASS = "org.eclipse.jetty.server.Server";

	private AcpListeners() {
	}

	/**
	 * Returns whether the SDK's own listener can run: {@code acp-streamable-http-jetty} and its
	 * Jetty server are both on the classpath. Checked without initialising either class. A
	 * framework that uses only the servlet may exclude the Jetty server, so this can be false
	 * while {@link #servlet} still works.
	 * @return true when {@link #listener} can be called
	 */
	public static boolean isListenerAvailable() {
		return isPresent(LISTENER_CLASS) && isPresent(JETTY_SERVER_CLASS);
	}

	static boolean isPresent(String className) {
		try {
			Class.forName(className, false, AcpListeners.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException | LinkageError ex) {
			return false;
		}
	}

	/**
	 * Returns the SDK's listener on the settings' listener host (loopback only unless set), port
	 * and path: HTTP/1.1, cleartext
	 * HTTP/2 and WebSocket upgrades on that one path, with the settings' limits and the
	 * listener's stream limit, and the default JSON mapper, on the SDK's own threads (virtual
	 * threads on JDK 21 and later). It is not started; give it to an {@link AcpListenerHost}.
	 * @param settings the agent settings
	 * @param factory the factory creating one agent per connection
	 * @return the listener, not started
	 * @throws IllegalStateException if {@code acp-streamable-http-jetty} or its Jetty server is
	 * not on the classpath; the message names the module
	 */
	public static StreamableHttpAcpAgentTransport listener(AcpAgentSettings settings, AcpAgentFactory factory) {
		return listener(settings, factory, AcpTransportThreads.sdkDefault());
	}

	/**
	 * Returns the SDK's listener as {@link #listener(AcpAgentSettings, AcpAgentFactory)} does,
	 * on the given threads. On JDK 21 and later the listener serves on Jetty's
	 * {@code VirtualThreadPool}: its tasks on the framework's executor when one is given, else on
	 * virtual threads of its own; with {@link AcpTransportThreads#platform()}, and on every JDK
	 * before 21, on Jetty's pool of platform threads. Give an executor that starts a thread per
	 * task (virtual threads), not a bounded pool: Jetty's selectors and acceptors hold their
	 * tasks for as long as the listener runs. The listener never shuts it down.
	 * @param settings the agent settings
	 * @param factory the factory creating one agent per connection
	 * @param threads the threads the listener serves on
	 * @return the listener, not started
	 * @throws IllegalStateException if {@code acp-streamable-http-jetty} or its Jetty server is
	 * not on the classpath; the message names the module
	 */
	public static StreamableHttpAcpAgentTransport listener(AcpAgentSettings settings, AcpAgentFactory factory,
			AcpTransportThreads threads) {
		if (!isListenerAvailable()) {
			throw new IllegalStateException("An ACP agent served over " + settings.transport().value() + " needs "
					+ MODULE + " (and its Jetty server) on the classpath");
		}
		AcpAgentSettings.Http http = settings.http();
		StreamableHttpAcpAgentTransportOptions.Builder options = settings.toOptionsBuilder(true)
			.virtualThreads(threads.virtualThreads());
		Executor executor = threads.executor();
		if (executor != null && VirtualThreads.isSupported()) {
			options.executor(executor);
		}
		return new StreamableHttpAcpAgentTransport(http.listener().port(), http.path(), AcpJsonMapper.createDefault(),
				factory, options.build());
	}

	/**
	 * Returns the SDK's servlet, for Streamable HTTP inside the framework's own Servlet container,
	 * with the settings' limits (not the listener's port or stream limit) and the default JSON
	 * mapper. The framework registers it at {@link AcpAgentSettings.Http#path()} with async
	 * support on, and calls {@link AcpServletHost#closeBeforeShutdown} before the container shuts
	 * down. The servlet upgrades WebSocket requests itself where the container has Jakarta
	 * WebSocket 2.1 (Tomcat, Jetty, Undertow); a container without it answers them 501.
	 * @param settings the agent settings
	 * @param factory the factory creating one agent per connection
	 * @return the servlet
	 */
	public static StreamableHttpAcpServlet servlet(AcpAgentSettings settings, AcpAgentFactory factory) {
		return new StreamableHttpAcpServlet(endpoint(settings, factory));
	}

	/**
	 * Returns the framework-neutral ACP endpoint with the settings' limits and allowed origins (not
	 * the listener's port, host or stream limit) and the default JSON mapper, for a framework that
	 * mounts it itself: in a {@link StreamableHttpAcpServlet} of its own, or on a router of its own
	 * through the host contract. The framework calls {@link AcpHttpEndpoint#closeGracefully()} before
	 * its server's graceful shutdown.
	 * @param settings the agent settings
	 * @param factory the factory creating one agent per connection
	 * @return the endpoint, not started
	 */
	public static AcpHttpEndpoint endpoint(AcpAgentSettings settings, AcpAgentFactory factory) {
		return AcpHttpEndpoint.create(AcpJsonMapper.createDefault(), factory, settings.toOptions(false));
	}

	/**
	 * Returns the endpoint as {@link #endpoint(AcpAgentSettings, AcpAgentFactory)} does, mapping
	 * each request's principal to its identity with {@code identities}, as a framework's security
	 * integration does.
	 * @param settings the agent settings
	 * @param factory the factory creating one agent per connection
	 * @param identities maps a request's principal to the identity its message is handled with
	 * @return the endpoint, not started
	 */
	public static AcpHttpEndpoint endpoint(AcpAgentSettings settings, AcpAgentFactory factory,
			AcpIdentityMapper identities) {
		return AcpHttpEndpoint.create(AcpJsonMapper.createDefault(), factory, settings.toOptions(false),
				identities::identityOf);
	}

}
