/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.util;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

import org.jspecify.annotations.Nullable;

/**
 * Virtual threads where the JDK has them (21 and later), without needing JDK 21 to compile:
 * the SDK targets Java 17, so it reaches {@code Thread.ofVirtual()} and
 * {@code Executors.newThreadPerTaskExecutor} reflectively. On JDK 21 to 23 a virtual thread
 * that blocks inside a {@code synchronized} block pins its carrier thread; JDK 24 removed that
 * (JEP 491).
 *
 * <p>Internal to the SDK; not part of its API.
 */
public final class VirtualThreads {

	/** {@code Thread.ofVirtual().name(String).factory()}, or null before JDK 21. */
	private static final @Nullable MethodHandle NAMED_FACTORY = namedFactory();

	/**
	 * {@code Thread.ofVirtual().name(String).inheritInheritableThreadLocals(false).factory()}, or
	 * null before JDK 21.
	 */
	private static final @Nullable MethodHandle ISOLATED_FACTORY = isolatedFactory();

	private static final @Nullable MethodHandle IS_VIRTUAL = isVirtualHandle();

	/** {@code Executors.newThreadPerTaskExecutor(ThreadFactory)}, or null before JDK 21. */
	private static final @Nullable MethodHandle PER_TASK = perTaskHandle();

	private VirtualThreads() {
	}

	/**
	 * Returns whether this JDK has virtual threads.
	 * @return true on JDK 21 and later
	 */
	public static boolean isSupported() {
		return isSupported(NAMED_FACTORY);
	}

	/*
	 * Each decision below takes the handles it decides on, so tests make both choices on any
	 * JDK: the coverage gate requires every branch of this class covered on JDK 17 and on 21.
	 */

	static boolean isSupported(@Nullable MethodHandle namedFactory) {
		return namedFactory != null;
	}

	/**
	 * Returns whether {@code thread} is a virtual thread.
	 * @param thread the thread
	 * @return true for a virtual thread; always false before JDK 21
	 */
	public static boolean isVirtual(Thread thread) {
		return isVirtual(IS_VIRTUAL, thread);
	}

	static boolean isVirtual(@Nullable MethodHandle isVirtual, Thread thread) {
		if (isVirtual == null) {
			return false;
		}
		try {
			return (boolean) isVirtual.invokeExact(thread);
		}
		catch (Throwable e) {
			return false;
		}
	}

	/**
	 * Returns a factory of virtual threads named {@code name} on JDK 21 and later, else of
	 * daemon platform threads named {@code name}. Either kind keeps no JVM alive.
	 * @param name the name of every thread the factory makes
	 * @return the factory
	 */
	public static ThreadFactory factoryOrDaemon(String name) {
		return factoryOrDaemon(NAMED_FACTORY, name);
	}

	static ThreadFactory factoryOrDaemon(@Nullable MethodHandle namedFactory, String name) {
		if (namedFactory != null) {
			try {
				return (ThreadFactory) namedFactory.invoke(name);
			}
			catch (Throwable e) {
				// Fall through to platform threads.
			}
		}
		return runnable -> {
			Thread thread = new Thread(runnable, name);
			thread.setDaemon(true);
			return thread;
		};
	}

	/**
	 * Returns a factory of threads named {@code name} that inherit no
	 * {@link InheritableThreadLocal} from the thread that creates them: virtual threads on JDK 21
	 * and later, else daemon platform threads. For a thread the SDK starts on whichever caller's
	 * thread happens to need it, which must not carry that caller's inheritable state into the
	 * work of others.
	 * @param name the name of every thread the factory makes
	 * @return the factory
	 */
	public static ThreadFactory isolatedFactoryOrDaemon(String name) {
		return isolatedFactoryOrDaemon(ISOLATED_FACTORY, name);
	}

	static ThreadFactory isolatedFactoryOrDaemon(@Nullable MethodHandle isolatedFactory, String name) {
		if (isolatedFactory != null) {
			try {
				return (ThreadFactory) isolatedFactory.invoke(name);
			}
			catch (Throwable e) {
				// Fall through to platform threads.
			}
		}
		return runnable -> {
			Thread thread = new Thread(null, runnable, name, 0, false);
			thread.setDaemon(true);
			return thread;
		};
	}

	/**
	 * Returns an executor that starts a virtual thread named {@code name} for each task, as
	 * {@code Executors.newVirtualThreadPerTaskExecutor()} does, on JDK 21 and later; null
	 * before. Shutting it down interrupts its running tasks on {@code shutdownNow()}.
	 * @param name the name of every thread it starts
	 * @return the executor, or null when the JDK has no virtual threads
	 */
	public static @Nullable ExecutorService newPerTaskExecutor(String name) {
		return newPerTaskExecutor(PER_TASK, NAMED_FACTORY, name);
	}

	static @Nullable ExecutorService newPerTaskExecutor(@Nullable MethodHandle perTask,
			@Nullable MethodHandle namedFactory, String name) {
		if (perTask == null || namedFactory == null) {
			return null;
		}
		try {
			return (ExecutorService) perTask.invoke(factoryOrDaemon(namedFactory, name));
		}
		catch (Throwable e) {
			return null;
		}
	}

	private static @Nullable MethodHandle perTaskHandle() {
		try {
			return MethodHandles.publicLookup()
				.findStatic(Executors.class, "newThreadPerTaskExecutor",
						MethodType.methodType(ExecutorService.class, ThreadFactory.class));
		}
		catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
	}

	/*
	 * The two factory handles below are built without a branch: on JDK 17 each returns null at its
	 * first lookup, and the coverage gate requires every branch of this class covered on 17 too.
	 */

	/** {@code name -> Thread.ofVirtual().name(name).factory()}, or null before JDK 21. */
	private static @Nullable MethodHandle namedFactory() {
		try {
			return MethodHandles.filterReturnValue(namedBuilder(), builderFactory());
		}
		catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
	}

	/**
	 * {@code name -> Thread.ofVirtual().name(name).inheritInheritableThreadLocals(false).factory()},
	 * or null before JDK 21.
	 */
	private static @Nullable MethodHandle isolatedFactory() {
		try {
			Class<?> ofVirtual = Class.forName("java.lang.Thread$Builder$OfVirtual");
			MethodHandle inherit = MethodHandles.publicLookup()
				.findVirtual(ofVirtual, "inheritInheritableThreadLocals", MethodType.methodType(ofVirtual, boolean.class));
			MethodHandle isolated = MethodHandles.filterReturnValue(namedBuilder(),
					MethodHandles.insertArguments(inherit, 1, false));
			return MethodHandles.filterReturnValue(isolated, builderFactory());
		}
		catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
	}

	/** {@code name -> Thread.ofVirtual().name(name)}; throws before JDK 21. */
	private static MethodHandle namedBuilder() throws ReflectiveOperationException {
		MethodHandles.Lookup lookup = MethodHandles.publicLookup();
		Class<?> ofVirtual = Class.forName("java.lang.Thread$Builder$OfVirtual");
		MethodHandle create = lookup.findStatic(Thread.class, "ofVirtual", MethodType.methodType(ofVirtual));
		MethodHandle name = lookup.findVirtual(ofVirtual, "name", MethodType.methodType(ofVirtual, String.class));
		return MethodHandles.collectArguments(name, 0, create);
	}

	/** {@code builder -> builder.factory()}, typed from {@code Thread.Builder.OfVirtual}; throws before JDK 21. */
	private static MethodHandle builderFactory() throws ReflectiveOperationException {
		Class<?> builder = Class.forName("java.lang.Thread$Builder");
		Class<?> ofVirtual = Class.forName("java.lang.Thread$Builder$OfVirtual");
		MethodHandle factory = MethodHandles.publicLookup()
			.findVirtual(builder, "factory", MethodType.methodType(ThreadFactory.class));
		return factory.asType(MethodType.methodType(ThreadFactory.class, ofVirtual));
	}

	private static @Nullable MethodHandle isVirtualHandle() {
		try {
			return MethodHandles.publicLookup()
				.findVirtual(Thread.class, "isVirtual", MethodType.methodType(boolean.class));
		}
		catch (ReflectiveOperationException | RuntimeException e) {
			return null;
		}
	}

}
