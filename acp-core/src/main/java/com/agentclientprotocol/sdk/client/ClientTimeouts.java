/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client;

import java.time.Duration;

import com.agentclientprotocol.sdk.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * The time limits a client puts on the requests it sends the agent, which the client builders'
 * {@code requestTimeout}, {@code promptTimeout} and {@code sessionSetupTimeout} set. All three are
 * Java SDK policy; ACP defines none. Kept apart from the builders only to keep them small.
 *
 * @param requestTimeout how long a request waits for its answer
 * @param promptTimeout how long a prompt turn may take; null for no limit
 * @param sessionSetupTimeout how long {@code session/new}, {@code session/load},
 * {@code session/resume} and {@code session/fork} wait for their answers; null when not set,
 * which means the request timeout; zero for no limit
 */
record ClientTimeouts(Duration requestTimeout, @Nullable Duration promptTimeout,
		@Nullable Duration sessionSetupTimeout) {

	/** The defaults: 60 seconds for every request, no limit on a prompt turn. */
	static final ClientTimeouts DEFAULTS = new ClientTimeouts(Duration.ofSeconds(60), null, null);

	/**
	 * Returns a copy with another request timeout.
	 * @throws IllegalArgumentException if {@code timeout} is null
	 */
	ClientTimeouts withRequestTimeout(Duration timeout) {
		Assert.notNull(timeout, "Request timeout must not be null");
		return new ClientTimeouts(timeout, this.promptTimeout, this.sessionSetupTimeout);
	}

	/**
	 * Returns a copy with a prompt timeout; zero means no limit.
	 * @throws IllegalArgumentException if {@code timeout} is null or negative
	 */
	ClientTimeouts withPromptTimeout(Duration timeout) {
		Assert.notNull(timeout, "Prompt timeout must not be null");
		Assert.isTrue(!timeout.isNegative(), "Prompt timeout must not be negative");
		return new ClientTimeouts(this.requestTimeout, timeout.isZero() ? null : timeout, this.sessionSetupTimeout);
	}

	/**
	 * Returns a copy with a session setup timeout; zero means no limit.
	 * @throws IllegalArgumentException if {@code timeout} is null or negative
	 */
	ClientTimeouts withSessionSetupTimeout(Duration timeout) {
		Assert.notNull(timeout, "Session setup timeout must not be null");
		Assert.isTrue(!timeout.isNegative(), "Session setup timeout must not be negative");
		return new ClientTimeouts(this.requestTimeout, this.promptTimeout, timeout);
	}

}
