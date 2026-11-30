/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent;

import java.time.Duration;

import com.agentclientprotocol.sdk.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * The time limits an agent puts on the requests it sends the client, which the builders'
 * {@code requestTimeout} and {@code userResponseTimeout} set: the request timeout for the requests
 * a machine answers (files, terminals, extension requests), and the user response timeout for the
 * requests that wait for the user ({@code session/request_permission},
 * {@code elicitation/create}). Both are Java SDK policy; ACP defines neither. Kept apart from the
 * builders only to keep them small.
 *
 * @param requestTimeout how long a request waits for its answer
 * @param userResponseTimeout how long a request that waits for the user waits for its answer;
 * null when not set, which means the request timeout; zero for no limit
 */
record RequestTimeouts(Duration requestTimeout, @Nullable Duration userResponseTimeout) {

	/** The defaults: 60 seconds for every request. */
	static final RequestTimeouts DEFAULTS = new RequestTimeouts(Duration.ofSeconds(60), null);

	/**
	 * Returns a copy with another request timeout.
	 * @throws IllegalArgumentException if {@code timeout} is null
	 */
	RequestTimeouts withRequestTimeout(Duration timeout) {
		Assert.notNull(timeout, "Timeout must not be null");
		return new RequestTimeouts(timeout, this.userResponseTimeout);
	}

	/**
	 * Returns a copy with a user response timeout.
	 * @throws IllegalArgumentException if {@code timeout} is null or negative
	 */
	RequestTimeouts withUserResponseTimeout(Duration timeout) {
		Assert.notNull(timeout, "Timeout must not be null");
		Assert.isTrue(!timeout.isNegative(), "Timeout must not be negative");
		return new RequestTimeouts(this.requestTimeout, timeout);
	}

	/**
	 * How long a request that waits for the user waits for its answer: the user response timeout
	 * when set, else the request timeout.
	 * @return the timeout, or null for no limit
	 */
	@Nullable Duration userWait() {
		if (this.userResponseTimeout == null) {
			return this.requestTimeout;
		}
		return this.userResponseTimeout.isZero() ? null : this.userResponseTimeout;
	}

}
