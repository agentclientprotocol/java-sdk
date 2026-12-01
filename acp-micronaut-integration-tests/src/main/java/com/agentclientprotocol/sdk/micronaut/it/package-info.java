/*
 * Copyright 2026-2026 the original author or authors.
 */

/**
 * An application whose {@link com.agentclientprotocol.sdk.micronaut.it.ClaimsAgent} runs in
 * process with configuration only ({@code acp.agent.transport.type=in-process}): no transport,
 * pair, client or lifecycle code, and two handler beans of its own. Its tests also serve the same
 * agent over Streamable HTTP and WebSocket on Micronaut's own server, behind
 * {@code micronaut-security}.
 *
 * <p>
 * The package is null-marked: every type is non-null unless annotated
 * {@link org.jspecify.annotations.Nullable @Nullable}.
 * </p>
 */
@NullMarked
package com.agentclientprotocol.sdk.micronaut.it;

import org.jspecify.annotations.NullMarked;
