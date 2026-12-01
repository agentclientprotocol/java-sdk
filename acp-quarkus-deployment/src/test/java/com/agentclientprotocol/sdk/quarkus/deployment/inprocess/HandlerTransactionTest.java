/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.inprocess;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.quarkus.runtime.AcpExecutors;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.Transactional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A handler never joins the JTA transaction of the application code that sent the prompt. With
 * the default {@code managed} handler executor, Quarkus' {@code ManagedExecutor} propagates the
 * submitting thread's contexts, the transaction among them; a handler running in the caller's
 * transaction can make the caller's commit fail ({@code ARJUNA016053}) when the caller does not
 * wait for the turn.
 */
class HandlerTransactionTest {

	@RegisterExtension
	static final QuarkusUnitTest app = new QuarkusUnitTest()
		.withApplicationRoot(jar -> jar.addClasses(TransactionAgent.class, Caller.class))
		.overrideConfigKey("quarkus.acp.agent.transport.type", "in-process");

	@Inject
	Caller caller;

	@Inject
	AcpExecutors executors;

	@Test
	void aPromptSentInsideATransactionIsHandledOutsideIt() throws Exception {
		String callers = caller.promptInTransaction();

		assertThat(callers).as("the caller's transaction").isNotEqualTo("none");
		assertThat(TransactionAgent.SEEN.get()).as("the transaction the prompt handler ran in").isEqualTo("none");
	}

	/**
	 * The handler executor itself clears the transaction, whichever thread submits to it, and
	 * still runs on Quarkus' worker pool.
	 */
	@Test
	void theHandlerExecutorRunsNoTaskInTheSubmittersTransaction() throws Exception {
		String[] seen = caller.submitInTransaction(executors.handlerExecutor());

		assertThat(seen[0]).as("the transaction a task on the handler executor ran in").isEqualTo("none");
		assertThat(seen[1]).as("the thread it ran on").startsWith("executor-thread");
	}

	static String describe(@Nullable Transaction transaction) {
		return transaction == null ? "none" : transaction.toString();
	}

	/** Application code that works in a transaction. */
	@ApplicationScoped
	public static class Caller {

		@Inject
		AcpSyncClient client;

		@Inject
		TransactionManager transactions;

		@Transactional
		public String promptInTransaction() throws Exception {
			String sessionId = this.client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of()))
				.sessionId();
			this.client.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("review"))));
			return describe(this.transactions.getTransaction());
		}

		/** The transaction the task ran in, and its thread's name. */
		@Transactional
		public String[] submitInTransaction(ExecutorService executor) throws Exception {
			assertThat(this.transactions.getTransaction()).isNotNull();
			return executor
				.submit(() -> new String[] { describe(this.transactions.getTransaction()),
						Thread.currentThread().getName() })
				.get(10, TimeUnit.SECONDS);
		}

	}

}
