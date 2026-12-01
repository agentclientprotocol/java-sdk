/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spring.boot.autoconfigure.security;


import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.agent.support.resolver.NativeIdentityResolver;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.integration.AcpClientCustomizer;
import com.agentclientprotocol.sdk.integration.AcpIdentityMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;

/**
 * Connects Spring Security to ACP when it is on the classpath, so the user an application request
 * was authenticated as reaches the {@code @AcpAgent}'s handlers:
 * <ul>
 * <li>in process, the application's client captures the user of the sending thread
 * ({@link SpringSecurityIdentityCapture}) for every call, and an {@code AcpReply} completed on a
 * request thread is answered by that request's user;</li>
 * <li>over HTTP (servlet or WebFlux host), each request's {@code Authentication} is the identity of
 * the message it delivers, and a connection is bound to its user by issuer and subject;</li>
 * <li>on the agent side, each handler runs with the message's {@code Authentication} in the
 * {@code SecurityContextHolder} and the {@code ReactiveSecurityContextHolder}
 * ({@link SpringSecurityIdentityScope}), cleared afterwards, so {@code @PreAuthorize} on the agent
 * bean works (with {@code @EnableMethodSecurity}); a handler method takes an
 * {@code Authentication} parameter, or an {@code @AuthenticationPrincipal} one.</li>
 * </ul>
 * Each piece is a bean that backs off when the application declares its own: an
 * {@link AcpAuthenticationMapper} (to set the issuer), an {@link AcpIdentityCapture}, an
 * {@link AcpIdentityScope}. The {@link SecurityContextHolderStrategy} is the application's bean
 * when it declares one, as Spring Security's own configuration uses it, and otherwise the
 * {@code SecurityContextHolder}'s.
 *
 * @author Mark Pollack
 * @since 0.83.0
 */
@AutoConfiguration(beforeName = { "com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent.AcpAgentAutoConfiguration",
		"com.agentclientprotocol.sdk.spring.boot.autoconfigure.agent.AcpAgentHttpAutoConfiguration",
		"com.agentclientprotocol.sdk.spring.boot.autoconfigure.client.AcpClientAutoConfiguration" })
@ConditionalOnClass({ SecurityContextHolder.class, AcpIdentity.class })
public class AcpSecurityAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean
	AcpAuthenticationMapper acpAuthenticationMapper() {
		return AcpAuthenticationMapper.defaults();
	}

	@Bean
	@ConditionalOnMissingBean
	AcpIdentityCapture acpIdentityCapture(ObjectProvider<SecurityContextHolderStrategy> strategy,
			AcpAuthenticationMapper mapper) {
		return new SpringSecurityIdentityCapture(strategy(strategy), mapper);
	}

	@Bean
	@ConditionalOnMissingBean
	AcpIdentityScope acpIdentityScope(ObjectProvider<SecurityContextHolderStrategy> strategy) {
		return new SpringSecurityIdentityScope(strategy(strategy));
	}

	/** The application's client sends as the user of the sending request. */
	@Bean
	AcpClientCustomizer acpIdentityCaptureCustomizer(AcpIdentityCapture capture) {
		return spec -> spec.identityCapture(capture);
	}

	/** An HTTP request's {@code Authentication}, as the servlet and WebFlux hosts hand it over. */
	@Bean
	@ConditionalOnMissingBean
	AcpIdentityMapper acpIdentityMapper(AcpAuthenticationMapper mapper) {
		return principal -> (principal instanceof Authentication authentication) ? mapper.toIdentity(authentication)
				: AcpIdentity.of(principal);
	}

	private static SecurityContextHolderStrategy strategy(ObjectProvider<SecurityContextHolderStrategy> strategy) {
		return strategy.getIfAvailable(SecurityContextHolder::getContextHolderStrategy);
	}

	/** The handler method parameters of an annotated agent. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(AcpAgentSupport.class)
	static class AgentParameters {

		@Bean
		ArgumentResolver acpAuthenticationResolver() {
			return new NativeIdentityResolver(Authentication.class);
		}

		@Bean
		ArgumentResolver acpAuthenticationPrincipalResolver() {
			return new AuthenticationPrincipalResolver();
		}

	}

}
