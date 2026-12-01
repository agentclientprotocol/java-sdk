/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment.security;

import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import jakarta.inject.Singleton;

/** The claims desk's membership: every adjuster works on every claim. */
@Singleton
public class MembersShareClaims implements AcpSessionAccess {

	@Override
	public boolean permits(String sessionId, String method, AcpIdentity owner, AcpIdentity identity) {
		return owner == null || owner.equals(identity) || (identity != null && identity.hasAuthority("adjuster"));
	}

}
