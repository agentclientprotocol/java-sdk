/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.http.server;

import java.security.Principal;

import org.jspecify.annotations.Nullable;

/**
 * Who a new connection is: its id, unique among the endpoint's connections, and the user it is
 * bound to, the principal of the request that opened it (the {@code initialize} POST or the
 * WebSocket handshake). The agent's transport returns that principal, and the endpoint refuses a
 * later request of another user.
 *
 * @param id the connection id
 * @param principal the authenticated user, or null for an unauthenticated connection
 * @author Mark Pollack
 */
record ConnectionBinding(String id, @Nullable Principal principal) {
}
