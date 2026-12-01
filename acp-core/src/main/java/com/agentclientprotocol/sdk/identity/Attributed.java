/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.identity;

import com.agentclientprotocol.sdk.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * An answer together with the user who gave it. An agent asks for one when the person who answers
 * may not be the person whose turn asked, as when a supervisor approves a tool call during an
 * adjuster's prompt: {@code context.client().requestPermissionAttributed(request)} emits the
 * client's answer with the identity the client carried beside it (in process, the identity of the
 * application request that completed the answer, see {@code AcpReply}), while
 * {@code context.getIdentity()} stays the turn's.
 *
 * @param <T> the answer's type
 * @param value the answer
 * @param identity who answered, or null when the answer came with no identity (over stdio, or
 * from a client that did not attribute it)
 * @author Mark Pollack
 * @since 0.83.0
 */
public record Attributed<T>(T value, @Nullable AcpIdentity identity) {

	/**
	 * Creates an attributed answer.
	 * @param value the answer; not null
	 * @param identity who answered, or null
	 * @throws IllegalArgumentException if {@code value} is null
	 */
	public Attributed {
		Assert.notNull(value, "The value must not be null");
	}

}
