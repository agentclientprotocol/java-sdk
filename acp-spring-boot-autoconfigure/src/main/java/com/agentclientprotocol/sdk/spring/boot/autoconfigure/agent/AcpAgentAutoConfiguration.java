/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.AcpSessionOwners;
import com.agentclientprotocol.sdk.agent.support.handler.ReturnValueHandler;
import com.agentclientprotocol.sdk.agent.support.interceptor.AcpInterceptor;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.integration.AcpAgentDiscovery;
import com.agentclientprotocol.sdk.integration.AcpAgentDiscovery.AgentCandidate;
import com.agentclientprotocol.sdk.integration.AcpAgentHost;
import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import com.agentclientprotocol.sdk.integration.AcpAgents;
import com.agentclientprotocol.sdk.integration.AcpInProcess;
import com.agentclientprotocol.sdk.spec.AcpAgentTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.util.ClassUtils;

/**
 * Serves the application's {@code @AcpAgent} bean: builds the agent from it, and starts and stops
 * the agent with the application context. With {@code acp-spring-boot-starter} on the classpath,
 * annotate one bean with {@code @AcpAgent} and this autoconfiguration does the rest. A client-only
 * application, which has no such bean, gets nothing from it.
 *
 * <p>It creates an {@link AcpAgentFactory} bean, which builds one agent per connection for the
 * Streamable HTTP endpoint ({@link AcpAgentHttpAutoConfiguration}); an {@code AcpAgentFactory} bean
 * of the application's own replaces it. When there is an {@code AcpAgentTransport} bean (the stdio
 * or in-process transport from {@link AcpAgentTransportAutoConfiguration}, or the application's
 * own), it also serves one agent on that transport: started with the context, and stopped with it,
 * waiting at most 30 seconds for a graceful stop. When the stdio transport ends on its own, the
 * context is closed, unless {@code spring.acp.agent.shutdown-on-transport-end=false}; the end of
 * any other transport never closes it. In process, the application's {@code AcpSyncClient} is
 * initialized right after the agent starts, so it is ready when the context has started.
 *
 * <p>The handler methods are found on the bean's own class, so a bean proxied by Spring AOP (CGLIB)
 * is served with its advice. {@code AcpInterceptor}, {@code ArgumentResolver} and
 * {@code ReturnValueHandler} beans are added to the agent in their bean order, and the timeouts and
 * the handler executor come from {@link AcpAgentProperties}. More than one {@code @AcpAgent} bean
 * fails the startup with an error naming them. On the HTTP endpoint every connection's agent calls
 * the same bean, so its handler methods must be thread-safe.
 *
 * <p>With {@code spring.acp.agent.enabled=false} it creates nothing: no factory and no agent, on
 * any transport, however many {@code @AcpAgent} beans there are.
 */
@AutoConfiguration(after = AcpAgentTransportAutoConfiguration.class)
@ConditionalOnClass(AcpAgentSupport.class)
@ConditionalOnProperty(prefix = "spring.acp.agent", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AcpAgentProperties.class)
public class AcpAgentAutoConfiguration {

	private static final Logger logger = LoggerFactory.getLogger(AcpAgentAutoConfiguration.class);

	// Back off for client-only applications: only start an agent lifecycle when the
	// application actually defines an @AcpAgent bean. The acp-spring-boot-starter serves
	// both clients and agents, so a client app legitimately has no @AcpAgent bean.
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnBean(AcpAgentTransport.class)
	static class SingleTransportAgentConfiguration {

		@Bean
		@ConditionalOnBean(annotation = AcpAgent.class)
		AcpAgentLifecycle acpAgentLifecycle(ApplicationContext applicationContext, AcpAgentTransport transport,
				AcpAgentProperties properties, ObjectProvider<AcpInterceptor> interceptors,
				ObjectProvider<ArgumentResolver> resolvers, ObjectProvider<ReturnValueHandler> returnValueHandlers) {
			AcpAgentSupport agent = builder(applicationContext, properties, interceptors, resolvers,
					returnValueHandlers)
				.transport(transport)
				.build();
			AcpAgentSettings settings = properties.toSettings();
			Runnable onTransportEnd = () -> {
			};
			if (settings.shutsDownWhenEnded(transport)
					&& applicationContext instanceof ConfigurableApplicationContext configurable) {
				onTransportEnd = () -> closeContext(configurable);
			}
			// In process, the client on the pair's other side is the application's: ready once started.
			ObjectProvider<AcpSyncClient> client = applicationContext.getBeanProvider(AcpSyncClient.class);
			Runnable afterStart = settings.inProcess() ? () -> AcpInProcess.initialize(client.getObject())
					: () -> {
					};
			return new AcpAgentLifecycle(new AcpAgentHost(agent, onTransportEnd), afterStart);
		}

	}

	// Listener-backed transports (Streamable HTTP) host one agent runtime per remote
	// connection, each dispatching to the same @AcpAgent bean, so its handlers must be
	// thread-safe. Lazy: built when an HTTP endpoint injects it, so an agent served on one
	// transport is discovered (and logged) once.
	@Bean
	@Lazy
	@ConditionalOnBean(annotation = AcpAgent.class)
	@ConditionalOnMissingBean
	AcpAgentFactory acpAgentFactory(ApplicationContext applicationContext, AcpAgentProperties properties,
			ObjectProvider<AcpInterceptor> interceptors, ObjectProvider<ArgumentResolver> resolvers,
			ObjectProvider<ReturnValueHandler> returnValueHandlers) {
		return builder(applicationContext, properties, interceptors, resolvers, returnValueHandlers).buildFactory();
	}

	private static AcpAgentSupport.Builder builder(ApplicationContext context, AcpAgentProperties properties,
			ObjectProvider<AcpInterceptor> interceptors, ObjectProvider<ArgumentResolver> resolvers,
			ObjectProvider<ReturnValueHandler> returnValueHandlers) {
		AgentCandidate<?> agent = findAgent(context);
		logger.info("Discovered @AcpAgent bean: {}", agent.userClass().getName());
		AcpAgentSupport.Builder builder = AcpAgents.builder(agent, properties.toSettings(),
				interceptors.orderedStream().toList(), resolvers.orderedStream().toList(),
				returnValueHandlers.orderedStream().toList(), HandlerExecutors.resolve(context, properties));
		// The framework's security adapter (AcpSecurityAutoConfiguration), and the application's
		// session membership check, when there are such beans.
		context.getBeanProvider(AcpIdentityScope.class).ifAvailable(builder::identityScope);
		context.getBeanProvider(AcpSessionAccess.class)
			.ifAvailable(access -> builder.sessionOwners(new AcpSessionOwners(access)));
		return builder;
	}

	private static AgentCandidate<?> findAgent(ApplicationContext context) {
		List<AgentCandidate<?>> candidates = Arrays.stream(context.getBeanNamesForAnnotation(AcpAgent.class))
			.<AgentCandidate<?>>map(name -> candidate(context, name))
			.toList();
		try {
			return AcpAgentDiscovery.requireSingle(candidates, "spring.acp.agent.enabled")
				.orElseThrow(() -> new IllegalStateException("No @AcpAgent bean"));
		}
		catch (IllegalStateException ex) {
			throw new BeanCreationException(String.valueOf(ex.getMessage()));
		}
	}

	private static AgentCandidate<Object> candidate(ApplicationContext context, String name) {
		Object bean = context.getBean(name);
		// The user class, not a CGLIB proxy's: the proxy's methods carry no annotations.
		@SuppressWarnings("unchecked")
		Class<Object> userClass = (Class<Object>) ClassUtils.getUserClass(bean);
		return new AgentCandidate<>(name, userClass, () -> bean);
	}

	private static void closeContext(ConfigurableApplicationContext context) {
		if (context.isActive()) {
			logger.info("ACP agent transport ended; closing the application context");
			context.close();
		}
	}

	/**
	 * Starts and stops the agent with the context. When the transport ends on its own
	 * (for stdio: the client closed the agent's input and every reply has been written),
	 * the agent has no one left to serve, so the host closes the application context,
	 * which lets a {@code spring.main.keep-alive} application exit.
	 */
	static class AcpAgentLifecycle implements SmartLifecycle {

		private static final Duration STOP_TIMEOUT = Duration.ofSeconds(30);

		private final AcpAgentHost host;

		private final Runnable afterStart;

		private volatile boolean running = false;

		AcpAgentLifecycle(AcpAgentHost host, Runnable afterStart) {
			this.host = host;
			this.afterStart = afterStart;
		}

		@Override
		public void start() {
			host.start();
			running = true;
			afterStart.run();
		}

		@Override
		public void stop() {
			host.stop(STOP_TIMEOUT);
			running = false;
		}

		@Override
		public boolean isRunning() {
			return running;
		}

	}

}
