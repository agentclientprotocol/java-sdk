/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import org.jspecify.annotations.Nullable;

/**
 * A client stand-in: records every prompt the queue sends, and who it is sent as, and lets the
 * test answer or fail it later. Nothing is sent anywhere. The user a submitting thread runs for is
 * whatever {@link #signedIn} holds on that thread.
 */
final class FakeSender implements AcpTurnQueue.TurnSender {

	/** One prompt the queue sent. */
	record Sent(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop,
			AcpTurnQueue.TurnCallback done) {

		void answer(PromptResponse response) {
			done.answered(response);
		}

		void fail(Throwable error) {
			done.failed(error);
		}

	}

	final List<Sent> sent = new CopyOnWriteArrayList<>();

	/** Stands in for the client's view of who the current thread's caller is. */
	final ThreadLocal<@Nullable AcpIdentity> signedIn = new ThreadLocal<>();

	@Override
	public void send(PromptRequest request, @Nullable AcpIdentity identity, CancellationSignal stop,
			AcpTurnQueue.TurnCallback done) {
		sent.add(new Sent(request, identity, stop, done));
	}

	@Override
	public @Nullable AcpIdentity currentIdentity() {
		return signedIn.get();
	}

	Sent get(int index) {
		return sent.get(index);
	}

	List<PromptRequest> requests() {
		return sent.stream().map(Sent::request).toList();
	}

}
