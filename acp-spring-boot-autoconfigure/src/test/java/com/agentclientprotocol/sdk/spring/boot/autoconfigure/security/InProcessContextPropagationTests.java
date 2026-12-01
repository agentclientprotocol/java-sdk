/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;

import java.util.concurrent.ExecutorService;

import io.micrometer.context.ContextRegistry;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Hooks;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.i18n.LocaleContextThreadLocalAccessor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.context.request.RequestAttributesThreadLocalAccessor;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The claims desk's concurrent users with Micrometer context propagation on: the application's
 * thread-local state travels with Reactor's subscriptions or with the handler executor's tasks.
 * Besides what registers itself (Spring Security's context, the current observation), the request's
 * attributes, its locale and the MDC key the controller sets are registered too, as an application
 * can. Neither way does a handler see another request's state, nor a REST request lose its own.
 */
class InProcessContextPropagationTests {

	@BeforeAll
	static void propagateRequestState() {
		ContextRegistry.getInstance()
			.registerThreadLocalAccessor(new RequestAttributesThreadLocalAccessor())
			.registerThreadLocalAccessor(new LocaleContextThreadLocalAccessor())
			.registerThreadLocalAccessor(new Slf4jThreadLocalAccessor("desk.user"));
	}

	@AfterAll
	static void stopPropagatingRequestState() {
		ContextRegistry.getInstance().removeThreadLocalAccessor(RequestAttributesThreadLocalAccessor.KEY);
		ContextRegistry.getInstance().removeThreadLocalAccessor(LocaleContextThreadLocalAccessor.KEY);
		ContextRegistry.getInstance().removeThreadLocalAccessor(Slf4jThreadLocalAccessor.KEY);
	}

	/**
	 * Reactor's automatic context propagation ({@code spring.reactor.context-propagation=auto}). A
	 * REST request keeps its own user, request, locale and MDC, though after its blocking call it may
	 * hold them in copies: Reactor restores the thread locals it captured through their accessors,
	 * and Spring Security's and Spring's request attributes' accessors set copies, as any
	 * {@code block()} on a {@code Sinks} source does under automatic propagation, without ACP.
	 */
	@Nested
	@SpringBootTest(classes = ClaimsDeskApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
			properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=in-process",
					"spring.acp.agent.handler-executor=deskHandlers", "spring.reactor.context-propagation=auto" })
	@DirtiesContext
	class AutomaticInReactor {

		@LocalServerPort
		private int port;

		@Autowired
		private ClaimsDeskApplication.DeskAgent agent;

		@Autowired
		@Qualifier("deskHandlerThreads")
		private ExecutorService handlerThreads;

		@AfterAll
		static void stopAutomaticPropagation() {
			Hooks.disableAutomaticContextPropagation();
		}

		@BeforeEach
		void clear() {
			agent.mismatches().clear();
			agent.inherited().clear();
		}

		@Test
		void concurrentUsersNeverSeeEachOthersRequest() throws Exception {
			new DeskBrowser(port).concurrentTurns(25);

			assertThat(agent.mismatches()).isEmpty();
			assertThat(agent.inherited()).isEmpty();
			assertThat(DeskBrowser.handlerThreadsState(handlerThreads)).containsOnly("clean");
		}

	}

	/**
	 * A handler executor that propagates the submitting thread's context to each task, with Spring's
	 * {@code ContextPropagatingTaskDecorator}, as an application's task executor can.
	 */
	@Nested
	@SpringBootTest(classes = ClaimsDeskApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT,
			properties = { "spring.autoconfigure.exclude=", "spring.acp.agent.transport.type=in-process",
					"spring.acp.agent.handler-executor=deskHandlers", "desk.propagating-handlers=true" })
	@DirtiesContext
	class OnTheHandlerExecutor {

		@LocalServerPort
		private int port;

		@Autowired
		private ClaimsDeskApplication.DeskAgent agent;

		@Autowired
		@Qualifier("deskHandlerThreads")
		private ExecutorService handlerThreads;

		@BeforeEach
		void clear() {
			agent.mismatches().clear();
			agent.inherited().clear();
		}

		@Test
		void concurrentUsersNeverSeeEachOthersRequest() throws Exception {
			new DeskBrowser(port).concurrentTurns(25);

			assertThat(agent.mismatches()).isEmpty();
			assertThat(agent.inherited()).isEmpty();
			assertThat(DeskBrowser.handlerThreadsState(handlerThreads)).containsOnly("clean");
		}

	}

}
