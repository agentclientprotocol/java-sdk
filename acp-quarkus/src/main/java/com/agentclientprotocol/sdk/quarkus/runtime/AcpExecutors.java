/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime;

import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.integration.AcpTransportThreads;
import com.agentclientprotocol.sdk.quarkus.AcpRuntimeConfig;
import com.agentclientprotocol.sdk.util.VirtualThreads;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.eclipse.microprofile.context.ThreadContext;

/**
 * The executor {@code quarkus.acp.handler-executor} selects: by default a {@code ManagedExecutor}
 * on Quarkus' worker pool that propagates every MicroProfile context of the submitting thread but
 * its transaction, or with {@code virtual} Quarkus' virtual-thread executor
 * ({@code @VirtualThreads}) on JDK 21 and later. The agent's handler methods and the client's
 * network transports run on it; Quarkus owns the threads and shuts them down. Part of the
 * extension's wiring.
 *
 * <p>A handler never joins the transaction of the code that sent its message: in process that is
 * the application's own request, which commits on its own schedule, and a handler working in its
 * transaction can make that commit fail ({@code ARJUNA016053}).
 */
@Singleton
public class AcpExecutors {

	private final ExecutorService executor;

	@Inject
	AcpExecutors(AcpRuntimeConfig config,
			@io.quarkus.virtual.threads.VirtualThreads Instance<ExecutorService> virtualThreads) {
		this(config, virtualThreads, AcpExecutors::managedWithoutTransaction, VirtualThreads.isSupported());
	}

	/** The choice with whether the JDK has virtual threads given, so tests make it on any JDK. */
	AcpExecutors(AcpRuntimeConfig config, Instance<ExecutorService> virtualThreads,
			Supplier<ExecutorService> managed, boolean jdkHasVirtualThreads) {
		this.executor = (config.handlerExecutor() == AcpRuntimeConfig.HandlerExecutor.VIRTUAL && jdkHasVirtualThreads
				&& virtualThreads.isResolvable()) ? virtualThreads.get() : managed.get();
	}

	/**
	 * A {@code ManagedExecutor} like Quarkus' default one, on its worker pool and propagating
	 * every context, except that the transaction is cleared: a task runs in no transaction.
	 */
	static ManagedExecutor managedWithoutTransaction() {
		return ManagedExecutor.builder()
			.propagated(ThreadContext.ALL_REMAINING)
			.cleared(ThreadContext.TRANSACTION)
			.build();
	}

	/** For tests: everything on {@code executor}. */
	AcpExecutors(ExecutorService executor) {
		this.executor = executor;
	}

	/**
	 * Returns the executor the handler methods run on.
	 * @return the executor
	 */
	public ExecutorService handlerExecutor() {
		return executor;
	}

	/**
	 * Returns the threads the client's WebSocket and Streamable HTTP transports run on: the same
	 * executor.
	 * @return the transport threads
	 */
	public AcpTransportThreads transportThreads() {
		return AcpTransportThreads.executor(executor);
	}

}
