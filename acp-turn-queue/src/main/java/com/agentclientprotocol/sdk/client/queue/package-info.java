/*
 * Copyright 2026-2026 the original author or authors.
 */

/**
 * A client-side queue for prompt turns (acp-turn-queue): {@link
 * com.agentclientprotocol.sdk.client.queue.AcpTurnQueue} lets several people, or several parts of
 * an application, prompt one ACP session through one client, each prompt waiting for the turn
 * before it instead of being refused. It is an SDK feature above the protocol, not part of the ACP
 * specification: the agent still sees one prompt at a time per session, as ACP requires.
 *
 * <p>
 * The package is null-marked: every type is non-null unless annotated
 * {@link org.jspecify.annotations.Nullable @Nullable}.
 * </p>
 */
@NullMarked
package com.agentclientprotocol.sdk.client.queue;

import org.jspecify.annotations.NullMarked;
