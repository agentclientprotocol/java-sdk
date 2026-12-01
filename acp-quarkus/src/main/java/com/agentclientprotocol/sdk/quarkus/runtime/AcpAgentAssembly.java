/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime;

import java.util.ArrayList;
import java.util.List;

import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.agent.support.handler.ReturnValueHandler;
import com.agentclientprotocol.sdk.agent.support.interceptor.AcpInterceptor;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.AcpSessionOwners;
import com.agentclientprotocol.sdk.integration.AcpAgentDiscovery.AgentCandidate;
import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import com.agentclientprotocol.sdk.integration.AcpAgents;
import com.agentclientprotocol.sdk.quarkus.AcpBuildTimeConfig;
import com.agentclientprotocol.sdk.quarkus.AcpRuntimeConfig;
import io.quarkus.arc.All;
import io.quarkus.arc.Arc;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Assembles the {@link AcpAgentSupport} builder for the application's {@code @AcpAgent} bean
 * ({@link AcpAgents}): the bean instance from the container, the configured timeouts, and the
 * interceptor, argument resolver and return value handler beans, then the Mutiny return types
 * ({@code Uni}, and {@code Multi} from a prompt handler), the {@code AcpIdentityScope} bean that puts
 * each message's user into Quarkus security (with Quarkus security), and the application's
 * {@code AcpSessionAccess} bean, which decides who may act on a session. The stdio host and the HTTP endpoint
 * build their agents from it; it exists only when an agent is served. Part of the extension's
 * wiring; an application does not use it directly.
 * <p>Handler methods block, so they run on the executor {@code quarkus.acp.handler-executor}
 * selects, never the Vert.x event loop and never a second pool of the SDK's: Quarkus'
 * {@code ManagedExecutor} worker pool by default, which propagates the application's contexts, or
 * with {@code virtual} its virtual-thread executor on JDK 21 and later.
 * <p>Handlers are discovered on the user's class (from the build-time index), not on the instance's
 * class, so a container subclass of the bean does not hide them. </p>
 *
 * @author Mark Pollack
 */
@Singleton
public class AcpAgentAssembly {

	private final AcpAgentClass agentClass;

	private final AcpAgentSettings settings;

	private final List<AcpInterceptor> interceptors;

	private final List<ArgumentResolver> argumentResolvers;

	private final List<ReturnValueHandler> returnValueHandlers;

	/** The security adapter's scope, with Quarkus security. */
	@Inject
	Instance<AcpIdentityScope> identityScope;

	/** The application's session membership check, if it declares one. */
	@Inject
	Instance<AcpSessionAccess> sessionAccess;

	AcpAgentAssembly(AcpAgentClass agentClass, AcpBuildTimeConfig buildTime, AcpRuntimeConfig runtime,
			@All List<AcpInterceptor> interceptors, @All List<ArgumentResolver> argumentResolvers,
			@All List<ReturnValueHandler> returnValueHandlers) {
		this.agentClass = agentClass;
		this.settings = AcpSettings.agent(buildTime, runtime);
		this.interceptors = interceptors;
		this.argumentResolvers = argumentResolvers;
		List<ReturnValueHandler> handlers = new ArrayList<>(returnValueHandlers);
		handlers.add(new UniReturnValueHandler());
		handlers.add(new MultiReturnValueHandler());
		this.returnValueHandlers = handlers;
	}

	/**
	 * Returns the agent settings, read from the configuration when this bean was created.
	 * @return the settings
	 */
	public AcpAgentSettings settings() {
		return settings;
	}

	/**
	 * Returns a new builder holding the agent bean and every setting except the transport. Each
	 * call looks the bean up in the container again.
	 * @return a new builder
	 */
	public AcpAgentSupport.Builder builder() {
		return builder(agentClass.type());
	}

	/**
	 * Returns a new factory serving one agent per remote connection, all on the one bean, for the
	 * HTTP endpoint. Every connection's agent calls the same bean, so its handler methods must be
	 * thread-safe.
	 * @return the agent factory
	 */
	public AcpAgentFactory factory() {
		return builder().buildFactory();
	}

	/**
	 * Closes the agent bean if it is {@code AutoCloseable}, once the agent has stopped: the hosts
	 * call it when the application stops. A failure is logged.
	 */
	public void closeAgentBean() {
		closeIfAutoCloseable(Arc.container().select(agentClass.type(), Any.Literal.INSTANCE).get());
	}

	/** Closes the bean if it is {@code AutoCloseable}, logging a failure. */
	static void closeIfAutoCloseable(Object bean) {
		if (bean instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			}
			catch (Exception ex) {
				org.slf4j.LoggerFactory.getLogger(AcpAgentAssembly.class)
					.warn("Closing the @AcpAgent bean {} failed: {}", bean.getClass().getName(), ex.toString(), ex);
			}
		}
	}

	private <T> AcpAgentSupport.Builder builder(Class<T> type) {
		T bean = Arc.container().select(type, Any.Literal.INSTANCE).get();
		AcpAgentSupport.Builder builder = AcpAgents.builder(new AgentCandidate<>(type.getName(), type, () -> bean),
				settings, interceptors, argumentResolvers, returnValueHandlers,
				Arc.container().select(AcpExecutors.class).get().handlerExecutor());
		return withIdentity(builder, identityScope, sessionAccess);
	}

	/**
	 * Applies the security adapter's scope (with Quarkus security) and the application's session
	 * membership check, when there are such beans.
	 * @param builder the agent's builder
	 * @param identityScope the scope bean, if any
	 * @param sessionAccess the session check bean, if any
	 * @return the builder
	 */
	static AcpAgentSupport.Builder withIdentity(AcpAgentSupport.Builder builder, Instance<AcpIdentityScope> identityScope,
			Instance<AcpSessionAccess> sessionAccess) {
		if (identityScope.isResolvable()) {
			builder.identityScope(identityScope.get());
		}
		if (sessionAccess.isResolvable()) {
			builder.sessionOwners(new AcpSessionOwners(sessionAccess.get()));
		}
		return builder;
	}

}
