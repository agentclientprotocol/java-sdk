/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;

/**
 * A client stand-in: records every prompt the queue sends, and lets the test answer or fail it
 * later. Nothing is sent anywhere.
 */
final class FakeSender implements AcpTurnQueue.TurnSender {

	/** One prompt the queue sent. */
	record Sent(PromptRequest request, CancellationSignal stop, AcpTurnQueue.TurnCallback done) {

		void answer(PromptResponse response) {
			done.answered(response);
		}

		void fail(Throwable error) {
			done.failed(error);
		}

	}

	final List<Sent> sent = new CopyOnWriteArrayList<>();

	@Override
	public void send(PromptRequest request, CancellationSignal stop, AcpTurnQueue.TurnCallback done) {
		sent.add(new Sent(request, stop, done));
	}

	Sent get(int index) {
		return sent.get(index);
	}

	List<PromptRequest> requests() {
		return sent.stream().map(Sent::request).toList();
	}

}
