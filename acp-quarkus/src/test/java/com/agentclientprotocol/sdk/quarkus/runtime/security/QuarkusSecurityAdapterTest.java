/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime.security;

import java.lang.reflect.Method;
import java.security.Principal;
import java.util.Set;

import com.agentclientprotocol.sdk.agent.support.invocation.AcpInvocationContext;
import com.agentclientprotocol.sdk.agent.support.invocation.AcpMethodParameter;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.quarkus.AcpSecurityIdentityMapper;
import io.quarkus.arc.InjectableContext;
import io.quarkus.arc.ManagedContext;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.runtime.IOThreadDetector;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import reactor.util.context.Context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Quarkus security adapter's parts, without a container: the capture reads the sending
 * request's concrete security identity without blocking the event loop; the scope runs a handler in
 * a request context of its own and leaves the thread's previous one as it was; the resolvers give a
 * handler the security identity and its principal.
 */
class QuarkusSecurityAdapterTest {

	private final CurrentIdentityAssociation association = mock(CurrentIdentityAssociation.class);

	private final ManagedContext requestContext = mock(ManagedContext.class);

	private final SecurityIdentity bob = user("bob");

	private final QuarkusIdentityCapture capture = new QuarkusIdentityCapture(association, requestContext,
			AcpSecurityIdentityMapper.defaults());

	@AfterEach
	void workerThread() {
		BlockingOperationControl.setIoThreadDetector(new IOThreadDetector[0]);
	}

	@Test
	void aWorkerThreadSendsAsItsRequestsUser() {
		when(requestContext.isActive()).thenReturn(true);
		when(association.getIdentity()).thenReturn(bob);

		AcpIdentity captured = capture.capture();

		assertThat(captured.subject()).isEqualTo("bob");
		assertThat(captured.nativeIdentity()).isSameAs(bob);
		assertThat(capture.capture(Context.empty()).blockOptional()).isEmpty();
	}

	@Test
	void aThreadWithoutARequestContextOrWithAnAnonymousUserSendsAsNoOne() {
		assertThat(capture.capture()).isNull();
		assertThat(capture.capture(Context.empty()).blockOptional()).isEmpty();
		verify(association, never()).getIdentity();

		when(requestContext.isActive()).thenReturn(true);
		SecurityIdentity anonymous = user("anonymous");
		when(anonymous.isAnonymous()).thenReturn(true);
		when(association.getIdentity()).thenReturn(anonymous);
		assertThat(capture.capture()).isNull();
	}

	@Test
	void theEventLoopNeverWaitsForTheIdentity() {
		BlockingOperationControl.setIoThreadDetector(new IOThreadDetector[] { () -> true });
		when(requestContext.isActive()).thenReturn(true);

		// Resolved already: read at once, and by a reactive call too.
		when(association.getDeferredIdentity()).thenReturn(Uni.createFrom().item(bob));
		assertThat(capture.capture().subject()).isEqualTo("bob");
		assertThat(capture.capture(Context.empty()).block().subject()).isEqualTo("bob");

		// Still resolving: no one now; the reactive call waits for it.
		when(association.getDeferredIdentity()).thenReturn(Uni.createFrom().nothing());
		assertThat(capture.capture()).isNull();

		// Failed: no one.
		when(association.getDeferredIdentity())
			.thenReturn(Uni.createFrom().failure(new AuthenticationFailedException("bad password")));
		assertThat(capture.capture()).isNull();
		verify(association, never()).getIdentity();
	}

	@Test
	void aHandlerRunsInARequestContextOfItsOwnWithTheMessagesUser() {
		QuarkusIdentityScope scope = new QuarkusIdentityScope(association, requestContext);

		AcpIdentityScope.Scope opened = scope.open(new AcpIdentity("bob", null, Set.of(), bob));
		verify(requestContext).activate();
		verify(association).setIdentity(bob);

		opened.close();
		verify(requestContext).terminate();
		verify(requestContext, never()).activate(any());
	}

	@Test
	void aRequestContextTheThreadAlreadyHadIsActiveAgainAndUntouchedAfter() {
		InjectableContext.ContextState carols = mock(InjectableContext.ContextState.class);
		when(requestContext.isActive()).thenReturn(true);
		when(requestContext.getState()).thenReturn(carols);
		QuarkusIdentityScope scope = new QuarkusIdentityScope(association, requestContext);

		scope.open(new AcpIdentity("bob", null, Set.of(), bob)).close();

		InOrder order = inOrder(requestContext, association);
		order.verify(requestContext).activate();
		order.verify(association).setIdentity(bob);
		order.verify(requestContext).terminate();
		order.verify(requestContext).activate(carols);
	}

	@Test
	void aMessageForNoOneRunsAsTheAnonymousUser() {
		QuarkusIdentityScope scope = new QuarkusIdentityScope(association, requestContext);

		scope.open(null).close();

		verify(requestContext).activate();
		verify(association, never()).setIdentity(any(SecurityIdentity.class));
		verify(requestContext).terminate();
	}

	@Test
	void anIdentityWithoutASecurityIdentityBecomesOne() {
		SecurityIdentity built = QuarkusIdentityScope
			.securityIdentityOf(new AcpIdentity("carol", "realm", Set.of("adjuster"), null));

		assertThat(built.getPrincipal().getName()).isEqualTo("carol");
		assertThat(built.getRoles()).containsExactly("adjuster");
		assertThat(built.isAnonymous()).isFalse();
		assertThat(QuarkusIdentityScope.securityIdentityOf(null)).isNull();
	}

	@Test
	void aFailureToSetTheIdentityEndsTheNewContext() {
		InjectableContext.ContextState outer = mock(InjectableContext.ContextState.class);
		when(requestContext.isActive()).thenReturn(true);
		when(requestContext.getState()).thenReturn(outer);
		doThrow(new IllegalStateException("no association")).when(association).setIdentity(bob);
		QuarkusIdentityScope scope = new QuarkusIdentityScope(association, requestContext);

		assertThatThrownBy(() -> scope.open(new AcpIdentity("bob", null, Set.of(), bob)))
			.hasMessage("no association");
		verify(requestContext).terminate();
		verify(requestContext).activate(outer);
	}

	@Test
	void aPrincipalParameterIsTheSecurityIdentitysPrincipal() throws Exception {
		SecurityIdentityPrincipalResolver resolver = new SecurityIdentityPrincipalResolver();
		AcpMethodParameter principal = parameter("principal", Principal.class);
		AcpMethodParameter other = parameter("other", String.class);
		assertThat(resolver.supportsParameter(principal)).isTrue();
		assertThat(resolver.supportsParameter(other)).isFalse();

		assertThat(resolver.resolveArgument(principal, context(new AcpIdentity("bob", null, Set.of(), bob))))
			.isSameAs(bob.getPrincipal());
		assertThat(((Principal) resolver.resolveArgument(principal, context(AcpIdentity.of("carol")))).getName())
			.isEqualTo("carol");
		assertThat(resolver.resolveArgument(principal, context(null))).isNull();
	}

	@Test
	void theProducersInstallTheCaptureOnTheClientAndResolveTheSecurityIdentity() throws Exception {
		AcpSecurityProducers producers = new AcpSecurityProducers();
		assertThat(producers.acpSecurityIdentityMapper().toIdentity(bob).subject()).isEqualTo("bob");
		AcpClient.AsyncSpec spec = mock(AcpClient.AsyncSpec.class);
		producers.acpIdentityCaptureCustomizer(capture).customize(spec);
		verify(spec).identityCapture(capture);
		assertThat(producers.acpSecurityIdentityPrincipalResolver()).isNotNull();

		AcpMethodParameter identity = parameter("identity", SecurityIdentity.class);
		assertThat(producers.acpSecurityIdentityResolver().supportsParameter(identity)).isTrue();
		assertThat(producers.acpSecurityIdentityResolver()
			.resolveArgument(identity, context(new AcpIdentity("bob", null, Set.of(), bob)))).isSameAs(bob);
	}

	private static SecurityIdentity user(String name) {
		SecurityIdentity identity = mock(SecurityIdentity.class);
		Principal principal = () -> name;
		when(identity.getPrincipal()).thenReturn(principal);
		return identity;
	}

	private static AcpInvocationContext context(AcpIdentity identity) {
		return AcpInvocationContext.builder().acpMethod("session/new").request(new Object()).identity(identity).build();
	}

	private static AcpMethodParameter parameter(String method, Class<?> type) throws Exception {
		Method handler = Handlers.class.getDeclaredMethod(method, type);
		return new AcpMethodParameter(handler, 0);
	}

	@SuppressWarnings("unused")
	private static final class Handlers {

		void principal(Principal principal) {
		}

		void other(String other) {
		}

		void identity(SecurityIdentity identity) {
		}

	}

}
