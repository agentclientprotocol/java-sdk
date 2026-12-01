/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;

import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.agent.support.handler.ReturnValueHandler;
import com.agentclientprotocol.sdk.agent.support.interceptor.AcpInterceptor;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.AcpSessionOwners;
import com.agentclientprotocol.sdk.integration.AcpAgentDiscovery;
import com.agentclientprotocol.sdk.integration.AcpAgentDiscovery.AgentCandidate;
import com.agentclientprotocol.sdk.integration.AcpAgentHost;
import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import com.agentclientprotocol.sdk.integration.AcpAgentTransports;
import com.agentclientprotocol.sdk.integration.AcpAgents;
import com.agentclientprotocol.sdk.integration.AcpHost;
import com.agentclientprotocol.sdk.integration.AcpIdentityMapper;
import com.agentclientprotocol.sdk.integration.AcpInProcess;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpAgentTransport;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Serves the application's {@code @AcpAgent} bean, from the application context's start to its
 * close. Add {@code acp-micronaut}, and annotate the agent class {@code @Singleton} (or another
 * bean-defining annotation) as well as {@code @AcpAgent}: it is a bean like any other, found from
 * its compile-time bean definition with no classpath scan. Exactly one such bean is allowed; with
 * none, as in a client-only application, nothing is started. The application rarely calls this
 * class itself. The module's README walks through an agent.
 *
 * <p>The transport comes from {@link AcpAgentConfiguration}:
 * <ul>
 * <li>{@code stdio} (default): the agent reads standard input and writes standard output, which
 * therefore must carry nothing else: send logging to standard error and turn off the banner
 * ({@code Micronaut.build(args).banner(false)}). The SDK's threads are daemons, so the runtime
 * holds the JVM open until the transport ends; when the client closes the agent's input and every
 * answer is written, the runtime closes the application context
 * ({@code acp.agent.shutdown-on-transport-end}), and the process exits. An application bean of type
 * {@code AcpAgentTransport} replaces stdio, for tests among others.</li>
 * <li>{@code http} or {@code websocket}: Micronaut's own HTTP server, which the application adds
 * ({@code micronaut-http-server-netty} and {@code micronaut-websocket}), serves Streamable HTTP and WebSocket on one path
 * ({@code acp.agent.transport.http.path}), on the server's port and behind its filters, so
 * {@code micronaut-security} protects it like any other route. The runtime creates the SDK's
 * framework-neutral endpoint ({@code AcpHttpEndpoint}); the module's own controller and WebSocket
 * hand it their requests. There is one agent per connection invoking the same bean, whose
 * handlers must therefore be thread-safe.</li>
 * </ul>
 *
 * <p>The agent's timeouts come from {@link AcpAgentConfiguration}. {@code AcpInterceptor},
 * {@code ArgumentResolver} and {@code ReturnValueHandler} beans are added to the agent, in their
 * bean order. The signed-in user of each message reaches the handlers through three optional beans,
 * which the module's security package declares when {@code micronaut-security} is present: an
 * {@code AcpIdentityScope} puts the user into the security context while a handler runs, an
 * {@code AcpIdentityMapper} turns each HTTP request's principal into the message's identity, and
 * an {@code AcpSessionAccess} bean, the application's, replaces the default check of who may act
 * on a session (its creator). Handler methods run on Micronaut's virtual-thread executor
 * ({@code TaskExecutors.VIRTUAL}) on JDK 21 and later; before, they run on the SDK's own pool.
 * Handler methods
 * may also return a {@code Mono}, a {@code CompletionStage} or a single-value Reactive Streams
 * {@code Publisher}, which {@code AcpAgentSupport} waits for.
 *
 * <p>Stopping: closing the context closes the agent gracefully, then at once: over stdio after at
 * most {@code acp.agent.shutdown-timeout} (10 seconds by default), over HTTP after at most
 * {@code acp.agent.transport.http.shutdown-timeout} (5 seconds by default) plus 5 seconds: open
 * SSE streams end with a closing comment. The agent closes as the context's stop begins
 * ({@code ShutdownEvent}), before any bean is destroyed, Netty's event loops included, and over
 * HTTP the close waits until Micronaut has written each stream's end. With
 * {@code micronaut.lifecycle.graceful-shutdown.enabled} the endpoint drains through Micronaut's
 * graceful shutdown, beside the server's own, which would otherwise wait for streams that never
 * end. On SIGTERM a JVM shutdown hook of the runtime's closes the agent, then the context. It is
 * registered whatever else runs: an application started without {@code Micronaut.run}, or
 * without an embedded server, has no hook of Micronaut's. Where Micronaut's hook runs too, both
 * close the context as Micronaut's does, a started server first, so they cannot deadlock and the
 * context closes once. With {@code acp.agent.enabled=false} this bean does not exist.
 */
@Singleton
@Requires(property = AcpAgentConfiguration.PREFIX + ".enabled", notEquals = StringUtils.FALSE)
public final class AcpAgentRuntime implements ApplicationEventListener<StartupEvent>, GracefulShutdownCapable {

	private static final Logger logger = LoggerFactory.getLogger(AcpAgentRuntime.class);

	/**
	 * What serving over HTTP needs besides this module, whose own Micronaut HTTP dependencies are
	 * optional so that a stdio agent starts no server: Micronaut's server, and its WebSocket API.
	 */
	static final List<String> HTTP_MODULES = List.of("io.micronaut:micronaut-http-server-netty",
			"io.micronaut:micronaut-websocket");

	/** Margin over the endpoint's own shutdown bound when closing waits for it. */
	private static final Duration CLOSE_MARGIN = Duration.ofSeconds(5);

	private final ApplicationContext context;

	private final AcpAgentConfiguration config;

	private final BeanProvider<AcpAgentTransport> transportBean;

	private final List<AcpInterceptor> interceptors;

	private final List<ArgumentResolver> argumentResolvers;

	private final List<ReturnValueHandler> returnValueHandlers;

	private final Object lock = new Object();

	private @Nullable AcpHost host;

	private @Nullable AgentCandidate<?> agentBean;

	private @Nullable Thread shutdownHook;

	/** Micronaut's HTTP server, once it has started; the context's close stops it first. */
	private volatile @Nullable EmbeddedServer server;

	private boolean started;

	private volatile boolean closing;

	AcpAgentRuntime(ApplicationContext context, AcpAgentConfiguration config,
			BeanProvider<AcpAgentTransport> transportBean, List<AcpInterceptor> interceptors,
			List<ArgumentResolver> argumentResolvers, List<ReturnValueHandler> returnValueHandlers) {
		this.context = context;
		this.config = config;
		this.transportBean = transportBean;
		this.interceptors = interceptors;
		this.argumentResolvers = argumentResolvers;
		this.returnValueHandlers = returnValueHandlers;
	}

	/**
	 * Starts serving the agent ({@link #start()}) when Micronaut publishes the
	 * {@code StartupEvent}, once the application context has started.
	 * @param event the startup event
	 */
	@Override
	public void onApplicationEvent(StartupEvent event) {
		start();
	}

	/**
	 * Starts serving the {@code @AcpAgent} bean, once; the application context's start does this.
	 * Does nothing when the application has no such bean, when it has started already, or once
	 * closing has begun. Returns once the transport or the endpoint has started. Over a single
	 * transport (stdio) it also starts a non-daemon thread that keeps the JVM up until the
	 * transport ends, since the SDK's own threads are daemons.
	 * @throws IllegalStateException if the application has more than one {@code @AcpAgent} bean, or
	 * asks for HTTP without Micronaut's HTTP server
	 */
	public void start() {
		synchronized (lock) {
			if (started || closing) {
				return;
			}
			started = true;
			AgentCandidate<?> agent = findAgent(context);
			if (agent == null) {
				logger.debug("No @AcpAgent bean; no ACP agent is started");
				return;
			}
			AcpAgentSettings settings = config.toSettings();
			logger.info("Serving @AcpAgent bean {} over {}", agent.userClass().getName(), settings.transport());
			// Handlers block: they run on Micronaut's virtual-thread executor where the JVM has
			// one, else on the SDK's own pool.
			AcpAgentSupport.Builder builder = AcpAgents.builder(agent, settings, interceptors, argumentResolvers,
					returnValueHandlers, virtualExecutor());
			// The security adapter, and the application's session membership check, when present.
			context.findBean(AcpIdentityScope.class).ifPresent(builder::identityScope);
			context.findBean(AcpSessionAccess.class)
				.ifPresent(access -> builder.sessionOwners(new AcpSessionOwners(access)));
			AcpHost newHost = createHost(builder, settings);
			// Before the host serves anything, so a SIGTERM after the first answer is handled.
			registerShutdownHook();
			try {
				newHost.start();
			}
			catch (RuntimeException ex) {
				removeShutdownHook();
				throw ex;
			}
			if (settings.servesHttp()) {
				logger.info("ACP agent served on Micronaut's HTTP server at {}", AcpEndpointHost.path(settings.http().path()));
			}
			this.host = newHost;
			this.agentBean = agent;
			if (settings.inProcess()) {
				// The client on the pair's other side is the application's: ready once started.
				context.findBean(AcpSyncClient.class).ifPresent(AcpInProcess::initialize);
			}
			else if (!settings.servesHttp()) {
				// The SDK's threads are daemons: hold the JVM while the stdio transport runs.
				newHost.holdJvmUntilTermination();
			}
		}
	}

	/**
	 * The endpoint the HTTP routes hand their requests to, while an agent is served over HTTP.
	 * @return the endpoint, or null over another transport, before the start and after the close
	 */
	@Nullable AcpHttpEndpoint endpoint() {
		AcpEndpointHost http = endpointHost();
		return (http != null) ? http.endpoint() : null;
	}

	/**
	 * The host of the endpoint, while an agent is served over HTTP.
	 * @return the host, or null over another transport, before the start and after the close
	 */
	@Nullable AcpEndpointHost endpointHost() {
		return (currentHost() instanceof AcpEndpointHost http) ? http : null;
	}

	/**
	 * Returns whether an agent is being served.
	 * @return true from a successful start until the close or the graceful shutdown begins
	 */
	public boolean isRunning() {
		return currentHost() != null && !closing;
	}

	/**
	 * Stops the agent gracefully when Micronaut's graceful shutdown asks: in-flight requests are
	 * answered or cancelled, and the transport closes, or over HTTP every connection: SSE streams
	 * end and WebSockets close with 1001. Completes at once when no agent is served.
	 * @return completes when the agent has stopped
	 */
	@Override
	public CompletionStage<?> shutdownGracefully() {
		AcpHost current = currentHost();
		if (current == null) {
			return CompletableFuture.completedFuture(null);
		}
		closing = true;
		return current.stopGracefully();
	}

	/**
	 * Closes the agent gracefully, then at once: over stdio after at most
	 * {@code acp.agent.shutdown-timeout} (10 seconds by default), over HTTP after at most
	 * {@code acp.agent.transport.http.shutdown-timeout} (5 seconds by default) plus 5 seconds. The
	 * application context's close does this. Later calls do nothing.
	 */
	@PreDestroy
	public void close() {
		AcpHost current;
		AgentCandidate<?> agent;
		synchronized (lock) {
			closing = true;
			current = this.host;
			agent = this.agentBean;
			this.host = null;
			this.agentBean = null;
		}
		removeShutdownHook();
		if (current != null) {
			logger.info("Stopping the ACP agent");
			current.stop(closeTimeout());
		}
		if (agent != null) {
			closeAgentBean(agent);
		}
	}

	/** Closes an {@code AutoCloseable} agent bean once the agent has stopped. */
	private static void closeAgentBean(AgentCandidate<?> agent) {
		if (agent.instance().get() instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			}
			catch (Exception ex) {
				logger.warn("Closing the @AcpAgent bean {} failed: {}", agent.userClass().getName(), ex.toString(), ex);
			}
		}
	}

	private @Nullable AcpHost currentHost() {
		synchronized (lock) {
			return host;
		}
	}

	/** How long {@link #close()} waits for the graceful close, by transport. */
	Duration closeTimeout() {
		if (!config.toSettings().servesHttp()) {
			return config.getShutdownTimeout();
		}
		Duration endpointTimeout = config.getTransport().getHttp().getShutdownTimeout();
		Duration bound = (endpointTimeout != null) ? endpointTimeout : Duration.ofSeconds(5);
		return bound.plus(CLOSE_MARGIN);
	}

	/**
	 * The single {@code @AcpAgent} bean, found from the annotation metadata the compiler wrote,
	 * or null when there is none.
	 * @throws IllegalStateException when there is more than one
	 */
	static @Nullable AgentCandidate<?> findAgent(ApplicationContext context) {
		List<AgentCandidate<?>> candidates = context.getBeanDefinitions(Qualifiers.byStereotype(AcpAgent.class))
			.stream()
			.<AgentCandidate<?>>map(definition -> candidate(context, definition))
			.toList();
		return AcpAgentDiscovery.requireSingle(candidates, AcpAgentConfiguration.PREFIX + ".enabled").orElse(null);
	}

	private static <T> AgentCandidate<T> candidate(ApplicationContext context, BeanDefinition<T> definition) {
		// The declared bean type, not the instance's class, carries the handler annotations.
		return new AgentCandidate<>(definition.getName(), definition.getBeanType(), () -> context.getBean(definition));
	}

	/**
	 * Micronaut's virtual-thread executor ({@code TaskExecutors.VIRTUAL}), present on JDK 21 and
	 * later. Not the blocking executor on older JDKs: that is the I/O pool, whose non-daemon
	 * threads outlive a context closed at the end of stdio input, so the process would not exit.
	 */
	private @Nullable ExecutorService virtualExecutor() {
		return context.findBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.VIRTUAL)).orElse(null);
	}

	private AcpHost createHost(AcpAgentSupport.Builder builder, AcpAgentSettings settings) {
		if (!settings.servesHttp()) {
			AcpAgentTransport transport = transportBean.isPresent() ? transportBean.get() : AcpAgentTransports.stdio();
			Runnable onTransportEnd = settings.shutsDownWhenEnded(transport) ? this::onTransportEnd : () -> {
			};
			return new AcpAgentHost(builder.transport(transport).build(), onTransportEnd);
		}
		if (!servesOnMicronautsServer()) {
			throw new IllegalStateException(AcpAgentConfiguration.PREFIX + ".transport.type="
					+ settings.transport().value() + " serves the agent on Micronaut's HTTP server: add "
					+ String.join(" and ", HTTP_MODULES) + " to the application");
		}
		AcpIdentityMapper mapper = context.findBean(AcpIdentityMapper.class).orElse(null);
		return new AcpEndpointHost((mapper != null)
				? AcpHttpEndpoint.create(AcpJsonMapper.createDefault(), builder.buildFactory(), settings.toOptions(false),
						mapper::identityOf)
				: AcpHttpEndpoint.create(AcpJsonMapper.createDefault(), builder.buildFactory(), settings.toOptions(false)));
	}

	/**
	 * Whether the application can serve the endpoint on Micronaut's server: it has an embedded
	 * server, and the WebSocket API the module's routes are built on (without it Micronaut leaves
	 * those routes out, and the path would answer 404).
	 */
	private boolean servesOnMicronautsServer() {
		ClassLoader loader = AcpAgentRuntime.class.getClassLoader();
		return context.containsBean(EmbeddedServer.class)
				&& ClassUtils.isPresent("io.micronaut.websocket.annotation.ServerWebSocket", loader)
				&& ClassUtils.isPresent("io.micronaut.http.annotation.Controller", loader);
	}

	/**
	 * Closes the agent, then the context, on SIGTERM. Registered whether or not Micronaut has a hook
	 * of its own: Micronaut registers one only for an embedded application that
	 * {@code Micronaut.run} started. Where both run, they run at once, and each closes the context
	 * the same way ({@link #closeContext()}), so the context closes once.
	 */
	private void registerShutdownHook() {
		Thread hook = new Thread(this::onSignal, "acp-agent-shutdown-hook");
		Runtime.getRuntime().addShutdownHook(hook);
		this.shutdownHook = hook;
	}

	private void onTransportEnd() {
		if (closing) {
			return;
		}
		logger.info("ACP agent transport ended; closing the application context");
		// On the host's thread, not the transport's: closing the context closes the transport.
		closeContext();
	}

	/**
	 * SIGTERM: closes the agent itself first, since the context may still be starting (it
	 * counts as running only once every startup listener has returned), then the context.
	 */
	void onSignal() {
		close();
		closeContext();
	}

	/**
	 * Records Micronaut's HTTP server once it has started, so that {@link #closeContext()} stops it
	 * before the context.
	 * @param started the server that published its {@code ServerStartupEvent}
	 */
	void serverStarted(EmbeddedServer started) {
		this.server = started;
	}

	/**
	 * Closes the context as Micronaut's own SIGTERM hook does: a started server first, then the
	 * context. A server's stop holds the server's monitor while it stops the context, and the
	 * context's stop holds the context's monitor while it stops the server bean; were this hook to
	 * close the context first while Micronaut's hook stops the server, each would hold the monitor
	 * the other waits for. In the one order, whichever comes second waits, then finds both stopped.
	 * The server is stopped even when it no longer counts as running: it stops counting as running
	 * as its stop begins, and stopping it again waits for that stop to end.
	 */
	private void closeContext() {
		EmbeddedServer started = this.server;
		if (started != null) {
			started.stop();
		}
		if (context.isRunning()) {
			context.close();
		}
	}

	private void removeShutdownHook() {
		Thread hook = this.shutdownHook;
		this.shutdownHook = null;
		if (hook == null || hook.equals(Thread.currentThread())) {
			return;
		}
		try {
			Runtime.getRuntime().removeShutdownHook(hook);
		}
		catch (IllegalStateException ex) {
			// The JVM is already shutting down; the hook runs or has run.
		}
	}

}
