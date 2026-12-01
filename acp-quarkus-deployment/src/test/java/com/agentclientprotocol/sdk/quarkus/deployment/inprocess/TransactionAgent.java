/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.inprocess;

import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Initialize;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import jakarta.inject.Inject;
import jakarta.transaction.SystemException;
import jakarta.transaction.TransactionManager;

/**
 * The agent of {@link HandlerTransactionTest}: its prompt handler records the JTA transaction its
 * thread is in, if any.
 */
@AcpAgent(name = "transaction-agent", version = "1.0")
public class TransactionAgent {

	/** The handler thread's transaction, a description of it, or {@code "none"}. */
	static final AtomicReference<String> SEEN = new AtomicReference<>("not prompted");

	@Inject
	TransactionManager transactions;

	@Initialize
	public AcpSchema.InitializeResponse initialize(AcpSchema.InitializeRequest request) {
		return AcpSchema.InitializeResponse.ok();
	}

	@NewSession
	public AcpSchema.NewSessionResponse newSession(AcpSchema.NewSessionRequest request) {
		return new AcpSchema.NewSessionResponse("claim-1", null, null);
	}

	@Prompt
	public AcpSchema.PromptResponse prompt(AcpSchema.PromptRequest request) throws SystemException {
		SEEN.set(HandlerTransactionTest.describe(this.transactions.getTransaction()));
		return AcpSchema.PromptResponse.endTurn();
	}

}
