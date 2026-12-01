/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.agent.support.resolver.ArgumentResolver;
import com.agentclientprotocol.sdk.agent.support.resolver.NativeIdentityResolver;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.integration.AcpIdentityMapper;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.utils.SecurityService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * With micronaut-security, in process: the user of the application request that sends reaches the
 * {@code @AcpAgent}'s handlers as an {@code Authentication} and a {@code Principal} parameter, and
 * through the application's {@code SecurityService} while the handler runs, on handler threads that
 * hold no one afterwards. A supervisor answers an adjuster's permission request on her own request,
 * and a session is its creator's unless a membership bean admits others.
 */
class InProcessSecurityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(20);

	private static final Authentication BOB = Authentication.build("bob", List.of("ADJUSTER"),
			Map.of("iss", "https://desk"));

	private static final Authentication CAROL = Authentication.build("carol", List.of("ADJUSTER"),
			Map.of("iss", "https://desk"));

	private static final Authentication ALICE = Authentication.build("alice", List.of("SUPERVISOR"),
			Map.of("iss", "https://desk"));

	@Test
	void theAdapterIsInstalledWithMicronautSecurity() {
		try (ApplicationContext context = desk(Map.of())) {
			assertThat(context.getBean(SecurityService.class)).isInstanceOf(AcpSecurityService.class);
			assertThat(context.getBean(AcpIdentityCapture.class)).isInstanceOf(MicronautSecurityIdentityCapture.class);
			assertThat(context.getBean(AcpIdentityScope.class)).isInstanceOf(MicronautSecurityIdentityScope.class);
			assertThat(context.getBean(AcpIdentityMapper.class)).isNotNull();
			assertThat(context.getBeansOfType(ArgumentResolver.class)).hasAtLeastOneElementOfType(NativeIdentityResolver.class);
		}
	}

	@Test
	void theRequestsUserReachesTheHandlerAndTheHandlerThreadsHoldNoOneAfter() throws Exception {
		try (ApplicationContext context = desk(Map.of())) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			String session = as(BOB, () -> newSession(client));
			as(BOB, () -> prompt(client, session, "look"));
			as(BOB, () -> client.setSessionMode(new AcpSchema.SetSessionModeRequest(session, "review")));

			assertThat(agent.seen).containsExactly("new:bob", "prompt:bob/true/bob/true/[ADJUSTER]/https://desk",
					"mode:bob");
			assertThat(handlerThreadsUsers(context)).containsOnly("-");
			assertThat(context.getBean(SecurityService.class).getAuthentication()).isEmpty();
		}
	}

	@Test
	void aMessageForNoOneRunsWithNoUser() {
		try (ApplicationContext context = desk(Map.of())) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			String session = newSession(client);
			prompt(client, session, "look");
			client.setSessionMode(new AcpSchema.SetSessionModeRequest(session, "review"));

			assertThat(agent.seen).containsExactly("new:-", "prompt:-/true/-/false/-/-", "mode:-");
		}
	}

	/**
	 * An identity the application builds itself has no micronaut-security object: the
	 * {@code Authentication} parameter is null, as it is the framework's own object only, while
	 * {@code SecurityService} answers with one built from the identity.
	 */
	@Test
	void anIdentityOfTheApplicationsOwnReachesTheSecurityService() throws Exception {
		try (ApplicationContext context = desk(Map.of())) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			AcpIdentity dave = new AcpIdentity("dave", "https://other", List.of("ADJUSTER"), null);
			String session = AcpIdentityContext.callAs(dave, () -> newSession(client));
			AcpIdentityContext.callAs(dave, () -> prompt(client, session, "look"));

			assertThat(agent.seen).containsExactly("new:-", "prompt:-/false/dave/true/-/-");
		}
	}

	@Test
	void aSupervisorAnswersAnAdjustersPermissionRequestOnHerOwnRequest() throws Exception {
		try (ApplicationContext context = desk(Map.of(SecurityTestBeans.SUPERVISOR, "true"))) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			SecurityTestBeans.Supervisor supervisor = context.getBean(SecurityTestBeans.Supervisor.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			String session = as(BOB, () -> newSession(client));
			CompletableFuture<AcpSchema.StopReason> bobsTurn = CompletableFuture
				.supplyAsync(() -> as(BOB, () -> prompt(client, session, "pay out")));
			AcpReply<AcpSchema.RequestPermissionResponse> waiting = supervisor.waiting.poll(TIMEOUT.toSeconds(),
					TimeUnit.SECONDS);
			assertThat(waiting).isNotNull();
			as(ALICE, () -> waiting
				.complete(new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionSelected("allow"))));

			assertThat(bobsTurn.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(AcpSchema.StopReason.END_TURN);
			assertThat(agent.seen).containsExactly("new:bob", "answered:alice turn:bob");
		}
	}

	@Test
	void anotherAdjusterCannotUseASessionByItsId() {
		try (ApplicationContext context = desk(Map.of())) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			String bobs = as(BOB, () -> newSession(client));

			assertThatThrownBy(() -> as(CAROL, () -> prompt(client, bobs, "look")))
				.isInstanceOfSatisfying(AcpError.class,
						error -> assertThat(error.getCode()).isEqualTo(AcpErrorCodes.RESOURCE_NOT_FOUND));
			assertThat(agent.seen).containsExactly("new:bob");
		}
	}

	@Test
	void aMembershipBeanAdmitsAnotherAdjusterAsHerself() {
		try (ApplicationContext context = desk(Map.of(SecurityTestBeans.MEMBERS, "true"))) {
			SecurityTestBeans.IdentityAgent agent = context.getBean(SecurityTestBeans.IdentityAgent.class);
			AcpSyncClient client = context.getBean(AcpSyncClient.class);

			String bobs = as(BOB, () -> newSession(client));
			as(CAROL, () -> prompt(client, bobs, "look"));

			assertThat(agent.seen).containsExactly("new:bob", "prompt:carol/true/carol/true/[ADJUSTER]/https://desk");
		}
	}

	/** The desk in process, its handlers on a fixed pool of two threads that a test can probe. */
	private static ApplicationContext desk(Map<String, Object> more) {
		Map<String, Object> properties = new HashMap<>(more);
		properties.put(SecurityTestBeans.AGENT, "true");
		properties.put("acp.agent.transport.type", "in-process");
		properties.put("micronaut.executors.virtual.type", "fixed");
		properties.put("micronaut.executors.virtual.number-of-threads", "2");
		return ApplicationContext.run(properties);
	}

	/** Runs {@code call} as if in a request micronaut-security authenticated as {@code user}. */
	private static <T> T as(Authentication user, java.util.function.Supplier<T> call) {
		MutableHttpRequest<Object> request = HttpRequest.GET("/claims");
		request.setUserPrincipal(user);
		return ServerRequestContext.with(request, call);
	}

	private static String newSession(AcpSyncClient client) {
		return client.newSession(new AcpSchema.NewSessionRequest("/claims", List.of())).sessionId();
	}

	private static AcpSchema.StopReason prompt(AcpSyncClient client, String session, String text) {
		return client.prompt(new AcpSchema.PromptRequest(session, List.of(new AcpSchema.TextContent(text))))
			.stopReason();
	}

	/** Who each of the two handler threads holds now, between calls: "-" for no one. */
	private static List<String> handlerThreadsUsers(ApplicationContext context) throws Exception {
		ExecutorService handlers = context.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.VIRTUAL));
		SecurityService security = context.getBean(SecurityService.class);
		CyclicBarrier everyThread = new CyclicBarrier(2);
		List<Future<String>> held = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			held.add(handlers.submit(() -> {
				everyThread.await(10, TimeUnit.SECONDS);
				return PropagatedContext.find().isPresent() ? "propagated context left"
						: security.username().orElse("-");
			}));
		}
		List<String> users = new ArrayList<>();
		for (Future<String> each : held) {
			users.add(each.get(10, TimeUnit.SECONDS));
		}
		return users;
	}

}
