/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.it;

import java.security.Principal;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Initialize;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.jspecify.annotations.Nullable;

/**
 * The agent of the acceptance tests: {@code @AcpAgent} and nothing of Micronaut's. A prompt
 * streams an update, asks permission, and streams what it was told. It records who sent each
 * prompt: the user Micronaut's security authenticated over HTTP, none in process.
 */
@AcpAgent(name = "claims-agent", version = "1.0")
public class ClaimsAgent implements AutoCloseable {

	public static final AtomicInteger CLOSES = new AtomicInteger();

	/** The name of each prompt's signed-in user, or {@code "(none)"}. */
	public static final List<String> PROMPTED_BY = new CopyOnWriteArrayList<>();

	@Initialize
	public AcpSchema.InitializeResponse initialize(AcpSchema.InitializeRequest request) {
		return AcpSchema.InitializeResponse.ok();
	}

	@NewSession
	public AcpSchema.NewSessionResponse newSession(AcpSchema.NewSessionRequest request) {
		return new AcpSchema.NewSessionResponse("claim-1", null, null);
	}

	@Prompt
	public AcpSchema.PromptResponse prompt(AcpSchema.PromptRequest request, SyncPromptContext context,
			@Nullable Principal user) {
		PROMPTED_BY.add(user != null ? user.getName() : "(none)");
		context.sendMessage("reviewing the claim");
		boolean approved = context.askPermission("approve the claim");
		context.sendMessage(approved ? "approved" : "refused");
		return AcpSchema.PromptResponse.endTurn();
	}

	@Override
	public void close() {
		CLOSES.incrementAndGet();
	}

}
