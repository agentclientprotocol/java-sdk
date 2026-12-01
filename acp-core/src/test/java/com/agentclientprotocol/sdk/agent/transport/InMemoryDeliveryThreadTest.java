/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.transport;

import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.util.VirtualThreads;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.scheduler.Schedulers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * The in-memory pair hands each message to the receiving side on a thread of its own, never on
 * the thread that sent it, so no state a sender left on its thread reaches the receiver's
 * handlers. In an application one client connection serves every user: the sender is one user's
 * web request, and a handler executor that copies the submitting thread's context (Spring's
 * {@code ContextPropagatingTaskDecorator}, a Quarkus {@code ManagedExecutor}) would otherwise
 * run another user's handler with that request's MDC, locale or request context.
 */
class InMemoryDeliveryThreadTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	/** Stands for any thread-local an application sets per request: MDC, locale, a request context. */
	private static final ThreadLocal<@Nullable String> REQUEST_USER = new ThreadLocal<>();

	/** Stands for inheritable request state: Spring's inheritable {@code RequestContextHolder}, MDC adapters. */
	private static final InheritableThreadLocal<@Nullable String> INHERITED_USER = new InheritableThreadLocal<>();

	private static final String HOOK = InMemoryDeliveryThreadTest.class.getName();

	@AfterEach
	void clear() {
		REQUEST_USER.remove();
		INHERITED_USER.remove();
		Schedulers.resetOnScheduleHook(HOOK);
	}

	@Test
	void aContextCopyingHandlerExecutorDoesNotCopyTheSendersThreadState() {
		Submission agentDispatch = new Submission();
		Submission clientDispatch = new Submission();
		ExecutorService agentPool = new ContextCopyingExecutor(Executors.newCachedThreadPool(), agentDispatch);
		ExecutorService clientPool = new ContextCopyingExecutor(Executors.newCachedThreadPool(), clientDispatch);
		AtomicReference<@Nullable String> seenByPrompt = new AtomicReference<>("unset");
		AtomicReference<@Nullable String> seenByUpdate = new AtomicReference<>("unset");
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
			.handlerExecutor(agentPool)
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse("session-1", null, null))
			.promptHandler((request, context) -> {
				seenByPrompt.set(REQUEST_USER.get());
				// The agent's handler thread sends too: its state must not reach the client's handlers.
				REQUEST_USER.set("agent-handler");
				try {
					context.sendMessage("hello");
				}
				finally {
					REQUEST_USER.remove();
				}
				return AcpSchema.PromptResponse.endTurn();
			})
			.build();
		AcpSyncClient client = AcpClient.sync(pair.clientTransport())
			.handlerExecutor(clientPool)
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(notification -> seenByUpdate.set(REQUEST_USER.get()))
			.build();
		try {
			agent.start();
			client.initialize();
			String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/workspace", List.of())).sessionId();
			agentDispatch.reset();
			clientDispatch.reset();

			Thread caller = Thread.currentThread();
			REQUEST_USER.set("alice");
			client.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("Hi"))));
			REQUEST_USER.remove();

			Thread agentSubmitter = agentDispatch.thread();
			Thread clientSubmitter = clientDispatch.thread();
			assertSoftly(softly -> {
				softly.assertThat(agentDispatch.copied()).as("thread state the agent's executor copied").isNull();
				softly.assertThat(seenByPrompt.get()).as("thread state the prompt handler saw").isNull();
				softly.assertThat(agentSubmitter)
					.as("the thread that handed the prompt to the agent's executor: %s", agentSubmitter)
					.isNotSameAs(caller);
				softly.assertThat(agentSubmitter.getName()).startsWith("acp-in-memory-agent-inbound");
				softly.assertThat(clientDispatch.copied()).as("thread state the client's executor copied").isNull();
				softly.assertThat(seenByUpdate.get()).as("thread state the update handler saw").isNull();
				softly.assertThat(clientSubmitter.getName()).startsWith("acp-in-memory-client-inbound");
			});
		}
		finally {
			client.close();
			agent.close();
			pair.closeGracefully().block(TIMEOUT);
			agentPool.shutdownNow();
			clientPool.shutdownNow();
		}
	}

	/**
	 * A Reactor schedule hook that copies the scheduling thread's state, as applications install
	 * to carry MDC across Reactor schedulers, must find none of the sender's state either: the
	 * hand-over itself is not a task scheduled from the sender's thread.
	 */
	@Test
	void aContextCopyingScheduleHookDoesNotCarryTheSendersThreadState() {
		Schedulers.onScheduleHook(HOOK, task -> {
			String copied = REQUEST_USER.get();
			return () -> {
				String own = REQUEST_USER.get();
				REQUEST_USER.set(copied);
				try {
					task.run();
				}
				finally {
					REQUEST_USER.set(own);
				}
			};
		});
		AtomicReference<@Nullable String> seenByPrompt = new AtomicReference<>("unset");
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse("session-1", null, null))
			.promptHandler((request, context) -> {
				seenByPrompt.set(REQUEST_USER.get());
				return AcpSchema.PromptResponse.endTurn();
			})
			.build();
		AcpSyncClient client = AcpClient.sync(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		try {
			agent.start();
			client.initialize();
			String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/workspace", List.of())).sessionId();

			REQUEST_USER.set("alice");
			client.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("Hi"))));
			REQUEST_USER.remove();

			assertThat(seenByPrompt.get()).as("thread state the prompt handler saw").isNull();
		}
		finally {
			client.close();
			agent.close();
			pair.closeGracefully().block(TIMEOUT);
		}
	}

	/**
	 * The default handler executors create a thread per call, which inherits from the thread that
	 * hands it the message. One user's request thread starts both sides and sends the first
	 * messages, so the delivery threads are created from it; still no handler on either side
	 * inherits its state.
	 */
	@Test
	void inheritableStateOfTheThreadThatStartsAndSendsReachesNoHandler() throws Exception {
		AtomicReference<@Nullable String> seenByPrompt = new AtomicReference<>("unset");
		AtomicReference<@Nullable String> seenByUpdate = new AtomicReference<>("unset");
		CountDownLatch updated = new CountDownLatch(1);
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse("session-1", null, null))
			.promptHandler((request, context) -> {
				seenByPrompt.set(INHERITED_USER.get());
				context.sendMessage("hello");
				return AcpSchema.PromptResponse.endTurn();
			})
			.build();
		AtomicReference<@Nullable AcpSyncClient> client = new AtomicReference<>();
		AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
		Thread request = new Thread(() -> {
			INHERITED_USER.set("alice");
			REQUEST_USER.set("alice");
			try {
				agent.start();
				AcpSyncClient connected = AcpClient.sync(pair.clientTransport())
					.requestTimeout(TIMEOUT)
					.sessionUpdateHandler(notification -> {
						seenByUpdate.set(INHERITED_USER.get());
						updated.countDown();
					})
					.build();
				client.set(connected);
				connected.initialize();
				String sessionId = connected.newSession(new AcpSchema.NewSessionRequest("/workspace", List.of()))
					.sessionId();
				connected.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("Hi"))));
			}
			catch (Throwable ex) {
				failure.set(ex);
			}
		}, "alice-request");
		try {
			request.start();
			request.join(TIMEOUT.toMillis());
			assertThat(failure.get()).as("the request's calls").isNull();
			assertThat(updated.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();

			assertSoftly(softly -> {
				softly.assertThat(seenByPrompt.get()).as("inheritable state the prompt handler saw").isNull();
				softly.assertThat(seenByUpdate.get()).as("inheritable state the update handler saw").isNull();
			});
		}
		finally {
			AcpSyncClient connected = client.get();
			if (connected != null) {
				connected.close();
			}
			agent.close();
			pair.closeGracefully().block(TIMEOUT);
		}
	}

	/**
	 * The delivery threads run with the context class loader of the thread that made the pair (the
	 * application's), not that of whichever thread starts them, so a handler executor that
	 * propagates the submitting thread's class loader, as Quarkus' {@code ManagedExecutor} does,
	 * runs the handlers with the application's. On Quarkus a handler that looked up a service
	 * ({@code ServiceLoader}, as {@code AcpJsonMapper.createDefault()} does) through another loader
	 * failed. (The SDK's default executor on JDK 17 is a pool whose threads keep the loader they
	 * were made with, so the test uses a propagating one on every JDK.)
	 */
	@Test
	void handlersRunWithTheClassLoaderOfTheThreadThatMadeThePair() throws Exception {
		ClassLoader application = new URLClassLoader(new URL[0], getClass().getClassLoader());
		AtomicReference<@Nullable ClassLoader> seenByPrompt = new AtomicReference<>();
		AtomicReference<@Nullable ClassLoader> seenByUpdate = new AtomicReference<>();
		CountDownLatch updated = new CountDownLatch(1);
		AtomicReference<@Nullable InMemoryTransportPair> made = new AtomicReference<>();
		Thread maker = new Thread(() -> made.set(InMemoryTransportPair.create()), "application-startup");
		maker.setContextClassLoader(application);
		maker.start();
		maker.join(TIMEOUT.toMillis());
		InMemoryTransportPair pair = made.get();
		assertThat(pair).isNotNull();
		// Everything else runs on a thread with another class loader, as a request thread may have.
		ClassLoader other = Thread.currentThread().getContextClassLoader();
		assertThat(other).isNotSameAs(application);
		ExecutorService agentPool = new ClassLoaderPropagatingExecutor(Executors.newCachedThreadPool());
		ExecutorService clientPool = new ClassLoaderPropagatingExecutor(Executors.newCachedThreadPool());
		AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
			.handlerExecutor(agentPool)
			.initializeHandler(request -> AcpSchema.InitializeResponse.ok())
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse("session-1", null, null))
			.promptHandler((request, context) -> {
				seenByPrompt.set(Thread.currentThread().getContextClassLoader());
				context.sendMessage("hello");
				return AcpSchema.PromptResponse.endTurn();
			})
			.build();
		agent.start();
		AcpSyncClient client = AcpClient.sync(pair.clientTransport())
			.handlerExecutor(clientPool)
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(notification -> {
				seenByUpdate.set(Thread.currentThread().getContextClassLoader());
				updated.countDown();
			})
			.build();
		try {
			client.initialize();
			String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/workspace", List.of())).sessionId();
			client.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("Hi"))));
			assertThat(updated.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();

			assertSoftly(softly -> {
				softly.assertThat(seenByPrompt.get()).as("the prompt handler's class loader").isSameAs(application);
				softly.assertThat(seenByUpdate.get()).as("the update handler's class loader").isSameAs(application);
			});
		}
		finally {
			client.close();
			agent.close();
			pair.closeGracefully().block(TIMEOUT);
			agentPool.shutdownNow();
			clientPool.shutdownNow();
		}
	}

	/** A delivery thread, started on a subscribing or sending thread, inherits none of its state. */
	@Test
	void aDeliveryThreadInheritsNothingFromTheThreadThatCreatesIt() throws InterruptedException {
		AtomicReference<@Nullable String> seen = new AtomicReference<>("unset");
		AtomicReference<@Nullable Thread> delivery = new AtomicReference<>();
		Thread creator = new Thread(() -> {
			INHERITED_USER.set("alice");
			delivery.set(InMemoryChannel.deliveryThreads("acp-in-memory-test", null)
				.newThread(() -> seen.set(INHERITED_USER.get())));
		});
		creator.start();
		creator.join(TIMEOUT.toMillis());
		Thread thread = delivery.get();
		assertThat(thread).isNotNull();

		thread.start();
		thread.join(TIMEOUT.toMillis());

		assertThat(seen.get()).as("inheritable state the delivery thread saw").isNull();
		assertThat(thread.getName()).isEqualTo("acp-in-memory-test");
		assertThat(thread.isDaemon()).isTrue();
	}

	@Test
	void theDeliveryThreadsEndWithTheConnection() throws InterruptedException {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AtomicReference<@Nullable Thread> agentInbound = new AtomicReference<>();
		AtomicReference<@Nullable Thread> clientInbound = new AtomicReference<>();
		pair.agentTransport().start(message -> message.doOnNext(m -> agentInbound.set(Thread.currentThread())))
			.block(TIMEOUT);
		pair.clientTransport().connect(message -> message.doOnNext(m -> clientInbound.set(Thread.currentThread())))
			.block(TIMEOUT);

		pair.clientTransport().sendMessage(request("1")).block(TIMEOUT);
		Thread agentThread = awaitSet(agentInbound);
		Thread clientThread = awaitSet(clientInbound);
		assertThat(agentThread.getName()).startsWith("acp-in-memory-agent-inbound");
		assertThat(clientThread.getName()).startsWith("acp-in-memory-client-inbound");
		// Virtual threads where the JDK has them, platform daemon threads on 17.
		assertThat(VirtualThreads.isVirtual(agentThread)).isEqualTo(Runtime.version().feature() >= 21);
		assertThat(VirtualThreads.isVirtual(clientThread)).isEqualTo(Runtime.version().feature() >= 21);
		assertThat(agentThread.isDaemon()).isTrue();
		assertThat(clientThread.isDaemon()).isTrue();

		pair.closeGracefully().block(TIMEOUT);

		agentThread.join(TIMEOUT.toMillis());
		clientThread.join(TIMEOUT.toMillis());
		assertThat(agentThread.isAlive()).as("agent inbound thread after the end").isFalse();
		assertThat(clientThread.isAlive()).as("client inbound thread after the end").isFalse();
	}

	private static Thread awaitSet(AtomicReference<@Nullable Thread> reference) throws InterruptedException {
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		Thread thread;
		while ((thread = reference.get()) == null && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(thread).as("delivery thread").isNotNull();
		return thread;
	}

	private static AcpSchema.JSONRPCRequest request(String id) {
		return new AcpSchema.JSONRPCRequest(AcpSchema.METHOD_INITIALIZE, id,
				new AcpSchema.InitializeRequest(1, new AcpSchema.ClientCapabilities()));
	}

	/** The thread that submitted the first task since a reset, and the state copied from it. */
	private static final class Submission {

		private volatile @Nullable Thread thread;

		private volatile @Nullable String copied;

		/** Records the first submission since the last reset. */
		synchronized void record(@Nullable String copiedState) {
			if (this.thread == null) {
				this.thread = Thread.currentThread();
				this.copied = copiedState;
			}
		}

		synchronized void reset() {
			this.thread = null;
			this.copied = null;
		}

		Thread thread() {
			Thread submitter = this.thread;
			assertThat(submitter).as("a task was submitted").isNotNull();
			return submitter;
		}

		@Nullable String copied() {
			return this.copied;
		}

	}

	/**
	 * Copies {@link #REQUEST_USER} from the submitting thread into the task, as a context
	 * propagating task decorator does.
	 */
	private static final class ContextCopyingExecutor extends AbstractExecutorService {

		private final ExecutorService delegate;

		private final Submission submission;

		ContextCopyingExecutor(ExecutorService delegate, Submission submission) {
			this.delegate = delegate;
			this.submission = submission;
		}

		@Override
		public void execute(Runnable task) {
			String copied = REQUEST_USER.get();
			this.submission.record(copied);
			this.delegate.execute(() -> {
				REQUEST_USER.set(copied);
				try {
					task.run();
				}
				finally {
					REQUEST_USER.remove();
				}
			});
		}

		@Override
		public void shutdown() {
			this.delegate.shutdown();
		}

		@Override
		public List<Runnable> shutdownNow() {
			return this.delegate.shutdownNow();
		}

		@Override
		public boolean isShutdown() {
			return this.delegate.isShutdown();
		}

		@Override
		public boolean isTerminated() {
			return this.delegate.isTerminated();
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
			return this.delegate.awaitTermination(timeout, unit);
		}

	}


	/**
	 * Runs each task with the context class loader of the thread that submitted it, as the
	 * application context of MicroProfile Context Propagation does.
	 */
	private static final class ClassLoaderPropagatingExecutor extends AbstractExecutorService {

		private final ExecutorService delegate;

		ClassLoaderPropagatingExecutor(ExecutorService delegate) {
			this.delegate = delegate;
		}

		@Override
		public void execute(Runnable task) {
			ClassLoader submitter = Thread.currentThread().getContextClassLoader();
			this.delegate.execute(() -> {
				Thread thread = Thread.currentThread();
				ClassLoader previous = thread.getContextClassLoader();
				thread.setContextClassLoader(submitter);
				try {
					task.run();
				}
				finally {
					thread.setContextClassLoader(previous);
				}
			});
		}

		@Override
		public void shutdown() {
			this.delegate.shutdown();
		}

		@Override
		public List<Runnable> shutdownNow() {
			return this.delegate.shutdownNow();
		}

		@Override
		public boolean isShutdown() {
			return this.delegate.isShutdown();
		}

		@Override
		public boolean isTerminated() {
			return this.delegate.isTerminated();
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
			return this.delegate.awaitTermination(timeout, unit);
		}

	}

}
