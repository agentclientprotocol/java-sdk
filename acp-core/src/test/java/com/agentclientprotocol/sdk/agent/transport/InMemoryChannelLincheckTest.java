/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.transport;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jetbrains.lincheck.datastructures.ModelCheckingOptions;
import org.jetbrains.lincheck.datastructures.Operation;
import org.jetbrains.lincheck.datastructures.Param;
import org.jetbrains.lincheck.datastructures.ThreadIdGen;
import org.jetbrains.lincheck.datastructures.Validate;
import org.junit.jupiter.api.Test;

/**
 * Model checks {@link InMemoryChannel}: several threads sending while another closes and the
 * receiver subscribes, a send before the subscription buffering its message and one after
 * handing it to the delivery executor. Here the executor keeps the tasks in the order given and
 * runs them afterwards, as the channel's single delivery thread does. A send is accepted exactly
 * when it comes before the close; every accepted message is delivered once, in each thread's
 * order, before the subscriber's flux completes; the flux completes once the channel is closed;
 * and the executor is shut down once the channel is both closed and subscribed to, not before.
 */
class InMemoryChannelLincheckTest {

	/** Multiplies the number of scenarios explored; CI's lincheck job raises it with -Dlincheck.scale. */
	private static final int SCALE = Integer.getInteger("lincheck.scale", 1);

	private static final int THREADS = 3;

	/** Lincheck numbers its threads from 1. */
	private static final int IDS = THREADS + 1;

	@Test
	void acceptedMessagesAreDeliveredOnceInOrderBeforeTheEnd() {
		new ModelCheckingOptions().iterations(10 * SCALE)
			.invocationsPerIteration(200)
			.threads(THREADS)
			.actorsPerThread(2)
			.actorsBefore(0)
			.actorsAfter(0)
			.sequentialSpecification(ChannelSpec.class)
			.check(Channel.class);
	}

	public static class Channel {

		private final DeferredExecutor delivery = new DeferredExecutor();

		private final InMemoryChannel<String> channel = new InMemoryChannel<>(this.delivery);

		/** What the subscriber received, in order. */
		private final Queue<String> delivered = new ConcurrentLinkedQueue<>();

		/** Messages each thread had accepted; each slot is touched only by its own thread. */
		private final int[] accepted = new int[IDS];

		private volatile boolean completed;

		private volatile boolean deliveredAfterCompletion;

		private final AtomicBoolean subscribed = new AtomicBoolean();

		@Operation
		public void subscribe() {
			if (!subscribed.compareAndSet(false, true)) {
				return; // the channel's receiver subscribes once
			}
			channel.subscribe(messages -> messages.subscribe(message -> {
				if (completed) {
					deliveredAfterCompletion = true;
				}
				delivered.add(message);
			}, error -> {
				throw new IllegalStateException(error);
			}, () -> completed = true));
		}

		@Operation
		public boolean send(@Param(gen = ThreadIdGen.class) int thread) {
			boolean sent = channel.send(thread + ":" + accepted[thread]);
			if (sent) {
				accepted[thread]++;
			}
			return sent;
		}

		@Operation
		public void close() {
			channel.close();
		}

		@Validate
		public void deliveredOnceInOrderBeforeTheEnd() {
			boolean shouldBeShutDown = channel.isClosed() && subscribed.get();
			if (delivery.isShutdown() != shouldBeShutDown) {
				throw new IllegalStateException("closed " + channel.isClosed() + ", subscribed " + subscribed.get()
						+ ", but shut down " + delivery.isShutdown());
			}
			subscribe();
			delivery.runAll();
			int[] next = new int[IDS];
			for (String message : delivered) {
				int thread = Integer.parseInt(message.substring(0, message.indexOf(':')));
				String inOrder = thread + ":" + next[thread]++;
				if (!message.equals(inOrder)) {
					throw new IllegalStateException("delivered " + delivered + ": expected " + inOrder);
				}
			}
			for (int thread = 1; thread < IDS; thread++) {
				if (next[thread] != accepted[thread]) {
					throw new IllegalStateException("thread " + thread + " had " + accepted[thread]
							+ " messages accepted, delivered " + delivered);
				}
			}
			if (deliveredAfterCompletion) {
				throw new IllegalStateException("a message was delivered after the flux completed: " + delivered);
			}
			if (channel.isClosed() != completed) {
				throw new IllegalStateException("closed " + channel.isClosed() + " but completed " + completed);
			}
		}

	}

	/**
	 * Keeps the tasks it is given, in order, and runs them when asked: the channel's delivery
	 * thread, run after the scenario. It refuses a task once shut down, as an executor does.
	 */
	static final class DeferredExecutor extends AbstractExecutorService {

		private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();

		private volatile boolean shutdown;

		@Override
		public void execute(Runnable task) {
			if (this.shutdown) {
				throw new RejectedExecutionException("shut down");
			}
			this.tasks.add(task);
		}

		void runAll() {
			Runnable task;
			while ((task = this.tasks.poll()) != null) {
				task.run();
			}
		}

		@Override
		public void shutdown() {
			this.shutdown = true;
		}

		@Override
		public List<Runnable> shutdownNow() {
			this.shutdown = true;
			return List.copyOf(this.tasks);
		}

		@Override
		public boolean isShutdown() {
			return this.shutdown;
		}

		@Override
		public boolean isTerminated() {
			return this.shutdown && this.tasks.isEmpty();
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) {
			return isTerminated();
		}

	}

	/** A send is accepted exactly when no close came before it. */
	public static class ChannelSpec {

		private boolean closed;

		public boolean send(int thread) {
			return !closed;
		}

		public void close() {
			closed = true;
		}

		public void subscribe() {
		}

	}

}
