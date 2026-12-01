/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime.security;

import com.agentclientprotocol.sdk.agent.support.resolver.NativeIdentityResolver;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.integration.AcpClientCustomizer;
import com.agentclientprotocol.sdk.quarkus.AcpSecurityIdentityMapper;
import io.quarkus.arc.Arc;
import io.quarkus.arc.DefaultBean;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * Connects Quarkus security to ACP, so the user an application request was authenticated as
 * reaches the {@code @AcpAgent}'s handlers. The extension adds these beans only when the
 * application has Quarkus security (the {@code io.quarkus.security} capability, which
 * {@code quarkus-security} and every authentication extension provide):
 * <ul>
 * <li>in process, the application's client captures the {@code SecurityIdentity} of the sending
 * request ({@link QuarkusIdentityCapture}) for every call, and an {@code AcpReply} completed on a
 * request is answered by that request's user;</li>
 * <li>over HTTP, each request's {@code SecurityIdentity} is the identity of the message it delivers
 * (the Vert.x host maps it with the {@link AcpSecurityIdentityMapper} bean), and a connection is
 * bound to its user by issuer and subject;</li>
 * <li>on the agent side, each handler runs in a request context of its own holding the message's
 * {@code SecurityIdentity} ({@link QuarkusIdentityScope}), terminated afterwards, so
 * {@code @RolesAllowed} on the agent bean works; a handler method takes a {@code SecurityIdentity}
 * parameter, and its {@code Principal} parameter is the security identity's principal.</li>
 * </ul>
 * The mapper, capture and scope are default beans: an application bean of the type replaces each.
 * Part of the extension's wiring; an application does not use it directly.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@Singleton
public class AcpSecurityProducers {

	/**
	 * The default mapping of a security identity.
	 * @return the mapper
	 */
	@Produces
	@Singleton
	@DefaultBean
	public AcpSecurityIdentityMapper acpSecurityIdentityMapper() {
		return AcpSecurityIdentityMapper.defaults();
	}

	/**
	 * Reads the sending request's user.
	 * @param association the current request's identity association
	 * @param mapper the mapper
	 * @return the capture
	 */
	@Produces
	@Singleton
	@DefaultBean
	public AcpIdentityCapture acpIdentityCapture(CurrentIdentityAssociation association,
			AcpSecurityIdentityMapper mapper) {
		return new QuarkusIdentityCapture(association, Arc.container().requestContext(), mapper);
	}

	/**
	 * Puts the message's user into Quarkus security around each handler.
	 * @param association the current request's identity association
	 * @return the scope
	 */
	@Produces
	@Singleton
	@DefaultBean
	public AcpIdentityScope acpIdentityScope(CurrentIdentityAssociation association) {
		return new QuarkusIdentityScope(association, Arc.container().requestContext());
	}

	/**
	 * The application's client sends as the user of the sending request.
	 * @param capture the capture
	 * @return the customizer
	 */
	@Produces
	@Singleton
	public AcpClientCustomizer acpIdentityCaptureCustomizer(AcpIdentityCapture capture) {
		return spec -> spec.identityCapture(capture);
	}

	/**
	 * A handler's {@code SecurityIdentity} parameter.
	 * @return the resolver
	 */
	@Produces
	@Singleton
	public NativeIdentityResolver acpSecurityIdentityResolver() {
		return new NativeIdentityResolver(SecurityIdentity.class);
	}

	/**
	 * A handler's {@code Principal} parameter, the security identity's principal.
	 * @return the resolver
	 */
	@Produces
	@Singleton
	public SecurityIdentityPrincipalResolver acpSecurityIdentityPrincipalResolver() {
		return new SecurityIdentityPrincipalResolver();
	}

}
