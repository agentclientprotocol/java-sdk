/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.ShutdownEvent;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.runtime.server.event.ServerShutdownEvent;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The runtime's SIGTERM hook ({@code AcpAgentRuntime.onSignal}) closes the agent and the context,
 * and runs beside Micronaut's own hook, which {@code Micronaut.run} registers for the server it
 * started and which stops that server and then closes the context. Micronaut's server stop holds
 * the server's monitor while it stops the context, and the context's stop holds the context's
 * monitor while it stops the server bean, so the two hooks must take them in the same order.
 */
class ShutdownHookTest {

	private static final String RENDEZVOUS = "test.shutdown.rendezvous";

	/** How long each side waits for the other at the rendezvous, so a fixed order never hangs. */
	private static final long RENDEZVOUS_SECONDS = 3;

	/** Both hooks return well within this; a deadlock never does. */
	private static final long HOOKS_SECONDS = 20;

	@BeforeEach
	void reset() {
		Rendezvous.reset();
		TestAgents.ClosingAgent.CLOSES.set(0);
	}

	/**
	 * Both hooks at once, each stopped where it holds its first monitor until the other holds its
	 * own: the context's monitor (where the context publishes its {@code ShutdownEvent}) and the
	 * server's (where the server publishes its {@code ServerShutdownEvent}). Taken in opposite
	 * orders, that is a deadlock every time; taken in the same order, one hook waits for the other.
	 */
	@Test
	void theRuntimesHookAndMicronautsHookTogetherStopTheApplication() throws Exception {
		Map<String, Object> properties = new HashMap<>();
		properties.put(TestAgents.CLOSING, "true");
		properties.put(RENDEZVOUS, "true");
		properties.put("acp.agent.transport.type", "http");
		properties.put("micronaut.server.port", "-1");
		EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
		ApplicationContext context = server.getApplicationContext();
		AcpAgentRuntime runtime = context.getBean(AcpAgentRuntime.class);
		assertThat(runtime.isRunning()).isTrue();
		// Created now, not while the hooks hold the monitors.
		context.getBean(ContextStopping.class);
		context.getBean(ServerStopping.class);

		Thread sdkHook = new Thread(runtime::onSignal, "acp-agent-shutdown-hook (test)");
		// What Micronaut.run's hook does: stop the embedded application, then close the context.
		Thread micronautHook = new Thread(() -> {
			try (context) {
				server.stop();
			}
		}, "micronaut-shutdown-hook (test)");
		sdkHook.setDaemon(true);
		micronautHook.setDaemon(true);
		sdkHook.start();
		micronautHook.start();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HOOKS_SECONDS);
		sdkHook.join(TimeUnit.SECONDS.toMillis(HOOKS_SECONDS));
		micronautHook.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));

		boolean stopped = !sdkHook.isAlive() && !micronautHook.isAlive();
		if (!stopped) {
			String dump = threadDump();
			System.out.println(dump);
			assertThat(stopped).as("both shutdown hooks return within %ss%n%s", HOOKS_SECONDS, dump).isTrue();
		}
		assertThat(Rendezvous.SERVER.getCount()).as("Micronaut's server stop ran").isZero();
		assertThat(Rendezvous.CONTEXT.getCount()).as("the context stop ran").isZero();
		assertThat(server.isRunning()).isFalse();
		assertThat(context.isRunning()).isFalse();
		assertThat(runtime.isRunning()).isFalse();
		assertThat(TestAgents.ClosingAgent.CLOSES).as("the AutoCloseable agent bean closed once").hasValue(1);
	}

	/** The runtime's hook alone, over HTTP: the server stops, then the context closes. */
	@Test
	void theRuntimesHookAloneStopsTheServerAndClosesTheContext() {
		Map<String, Object> properties = new HashMap<>();
		properties.put(TestAgents.CLOSING, "true");
		properties.put("acp.agent.transport.type", "http");
		properties.put("micronaut.server.port", "-1");
		EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
		AcpAgentRuntime runtime = server.getApplicationContext().getBean(AcpAgentRuntime.class);

		runtime.onSignal();

		assertThat(server.isRunning()).isFalse();
		assertThat(server.getApplicationContext().isRunning()).isFalse();
		assertThat(runtime.isRunning()).isFalse();
		assertThat(TestAgents.ClosingAgent.CLOSES).hasValue(1);
	}

	/** Without a server, as over stdio or in process: the hook closes the agent, then the context. */
	@Test
	void withoutAServerTheRuntimesHookClosesTheAgentThenTheContext() {
		Map<String, Object> properties = new HashMap<>(TestAgents.echoInMemory());
		properties.remove(TestAgents.ECHO);
		properties.put(TestAgents.CLOSING, "true");
		ApplicationContext context = ApplicationContext.run(properties);
		AcpAgentRuntime runtime = context.getBean(AcpAgentRuntime.class);
		assertThat(runtime.isRunning()).isTrue();

		runtime.onSignal();

		assertThat(runtime.isRunning()).isFalse();
		assertThat(context.isRunning()).isFalse();
		assertThat(TestAgents.ClosingAgent.CLOSES).hasValue(1);
	}

	private static String threadDump() {
		ThreadMXBean threads = ManagementFactory.getThreadMXBean();
		StringBuilder dump = new StringBuilder();
		long[] deadlocked = threads.findMonitorDeadlockedThreads();
		dump.append((deadlocked != null) ? "Found one Java-level deadlock:\n" : "No Java-level deadlock found\n");
		for (ThreadInfo info : threads.dumpAllThreads(true, true)) {
			if (!info.getThreadName().contains("shutdown-hook")) {
				continue;
			}
			dump.append('"').append(info.getThreadName()).append("\" ").append(info.getThreadState());
			if (info.getLockName() != null) {
				dump.append(" waiting to lock ").append(info.getLockName());
			}
			if (info.getLockOwnerName() != null) {
				dump.append(" held by \"").append(info.getLockOwnerName()).append('"');
			}
			dump.append('\n');
			for (StackTraceElement frame : info.getStackTrace()) {
				dump.append("\tat ").append(frame).append('\n');
				for (var monitor : info.getLockedMonitors()) {
					if (frame.equals(monitor.getLockedStackFrame())) {
						dump.append("\t- locked ").append(monitor).append('\n');
					}
				}
			}
		}
		return dump.toString();
	}

	/**
	 * Holds whichever hook reaches its point first until the other reaches its own, for at most
	 * {@link #RENDEZVOUS_SECONDS} seconds.
	 */
	static final class Rendezvous {

		static volatile CountDownLatch CONTEXT = new CountDownLatch(1);

		static volatile CountDownLatch SERVER = new CountDownLatch(1);

		private Rendezvous() {
		}

		static void reset() {
			CONTEXT = new CountDownLatch(1);
			SERVER = new CountDownLatch(1);
		}

		static void arrive(CountDownLatch mine, CountDownLatch theirs) {
			mine.countDown();
			try {
				theirs.await(RENDEZVOUS_SECONDS, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}

	}

	/** Runs while the context's stop holds the context's monitor. */
	@Singleton
	@Requires(property = RENDEZVOUS, value = "true")
	static class ContextStopping implements ApplicationEventListener<ShutdownEvent> {

		@Override
		public void onApplicationEvent(ShutdownEvent event) {
			Rendezvous.arrive(Rendezvous.CONTEXT, Rendezvous.SERVER);
		}

	}

	/** Runs while the server's stop holds the server's monitor, before it stops the context. */
	@Singleton
	@Requires(property = RENDEZVOUS, value = "true")
	static class ServerStopping implements ApplicationEventListener<ServerShutdownEvent> {

		@Override
		public void onApplicationEvent(ServerShutdownEvent event) {
			Rendezvous.arrive(Rendezvous.SERVER, Rendezvous.CONTEXT);
		}

	}

}
