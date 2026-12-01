/*
 * Copyright 2026-2026 the original author or authors.
 */

/**
 * The Quarkus security adapter: the user a Quarkus request was authenticated as reaches the
 * {@code @AcpAgent}'s handlers, in process and over HTTP. The extension adds its beans only when the
 * application has Quarkus security. Internal: an application declares an
 * {@link com.agentclientprotocol.sdk.quarkus.AcpSecurityIdentityMapper} or an
 * {@link com.agentclientprotocol.sdk.identity.AcpSessionAccess} bean to change what it does.
 */
@NullMarked
package com.agentclientprotocol.sdk.quarkus.runtime.security;

import org.jspecify.annotations.NullMarked;
