/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.support;

import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.support.resolver.NativeIdentityResolver;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.ExtRequest;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.AcpSessionOwners;
import com.agentclientprotocol.sdk.json.TypeRef;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpSchema.AgentMessageChunk;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The signed-in user reaches an annotated agent's handler methods: as an {@code AcpIdentity}, a
 * {@code Principal} and a framework's own type (a {@link Badge} stands in for one), in the
 * framework's security context for the length of the call (a thread-local stands in), in the
 * Reactor context of a {@code Mono} the method returns, and in an extension method beside its
 * params. Sessions belong to their creator across the connections of one factory.
 */
class AcpAgentSupportIdentityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	/** A framework's own object for the user. */
	record Badge(String holder) implements Principal {

		@Override
		public String getName() {
			return holder;
		}

	}

	private static final AcpIdentity BOB = new AcpIdentity("bob", null, List.of("ROLE_ADJUSTER"), new Badge("bob"));

	private static final AcpIdentity CAROL = new AcpIdentity("carol", null, List.of(), new Badge("carol"));

	private static final ThreadLocal<AcpIdentity> SECURITY = new ThreadLocal<>();

	private static final AcpIdentityScope SCOPE = identity -> {
		AcpIdentity previous = SECURITY.get();
		SECURITY.set(identity);
		return () -> SECURITY.set(previous);
	};

	private final ExecutorService handlers = Executors.newSingleThreadExecutor();

	private final List<AutoCloseable> closing = new ArrayList<>();

	@AfterEach
	void tearDown() throws Exception {
		for (AutoCloseable resource : closing) {
			resource.close();
		}
		handlers.shutdownNow();
		handlers.awaitTermination(5, TimeUnit.SECONDS);
	}

	@AcpAgent
	static class WhoAgent {

		final List<String> seen = new CopyOnWriteArrayList<>();

		@Prompt
		PromptResponse prompt(PromptRequest request, AcpIdentity identity, Principal principal, Badge badge,
				SyncPromptContext context) {
			seen.add(identity.subject() + "/" + principal.getName() + "/" + badge.holder() + "/"
					+ SECURITY.get().subject() + "/" + context.getIdentity().subject());
			return PromptResponse.endTurn();
		}

		@ExtRequest("_test/whoami")
		Map<String, Object> whoami(Map<String, Object> params, Badge badge) {
			return Map.of("badge", (badge != null) ? badge.holder() : "-", "x", params.getOrDefault("x", "-"));
		}

	}

	@AcpAgent
	static class ReactiveAgent {

		@Prompt
		Mono<String> prompt() {
			return Mono.deferContextual(ctx -> Mono.just(
					"for " + AcpIdentityContext.read(ctx).map(AcpIdentity::subject).orElse("nobody")));
		}

	}

	private AcpAsyncClient connect(AcpAgentSupport.Builder builder) {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpAgentSupport agent = builder.transport(pair.agentTransport()).requestTimeout(TIMEOUT).build();
		agent.start();
		closing.add(agent);
		AcpAsyncClient client = AcpClient.async(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		client.initialize().block(TIMEOUT);
		return client;
	}

	private static <T> Mono<T> as(AcpIdentity identity, Mono<T> call) {
		return call.contextWrite(AcpIdentityContext.with(identity));
	}

	@Test
	void aHandlerMethodTakesTheUserInEveryFormAndRunsInItsSecurityContext() throws Exception {
		WhoAgent bean = new WhoAgent();
		AcpAsyncClient client = connect(AcpAgentSupport.create(bean)
			.handlerExecutor(handlers)
			.identityScope(SCOPE)
			.argumentResolver(new NativeIdentityResolver(Badge.class)));

		String session = as(BOB, client.newSession(new NewSessionRequest("/w", List.of()))).block(TIMEOUT)
			.sessionId();
		as(BOB, client.prompt(new PromptRequest(session, List.of(new TextContent("hi"))))).block(TIMEOUT);

		assertThat(bean.seen).containsExactly("bob/bob/bob/bob/bob");
		assertThat(handlers.submit(SECURITY::get).get(5, TimeUnit.SECONDS)).as("cleared after the call").isNull();
	}

	@Test
	void anExtensionMethodTakesTheFrameworksTypeBesideItsParams() {
		AcpAsyncClient client = connect(
				AcpAgentSupport.create(new WhoAgent()).argumentResolver(new NativeIdentityResolver(Badge.class)));

		Map<String, Object> signedIn = as(CAROL, client.sendExtRequest("_test/whoami", Map.of("x", 1),
				new TypeRef<Map<String, Object>>() {
				})).block(TIMEOUT);
		Map<String, Object> anonymous = client.sendExtRequest("_test/whoami", Map.of("x", 2),
				new TypeRef<Map<String, Object>>() {
				}).block(TIMEOUT);

		assertThat(signedIn).containsEntry("badge", "carol").containsEntry("x", 1);
		assertThat(anonymous).containsEntry("badge", "-").containsEntry("x", 2);
	}

	@Test
	void aMonoTheMethodReturnsSeesTheMessagesIdentity() {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpAgentSupport agent = AcpAgentSupport.create(new ReactiveAgent())
			.transport(pair.agentTransport())
			.requestTimeout(TIMEOUT)
			.build();
		agent.start();
		closing.add(agent);
		List<String> said = new CopyOnWriteArrayList<>();
		AcpAsyncClient client = AcpClient.async(pair.clientTransport())
			.requestTimeout(TIMEOUT)
			.sessionUpdateHandler(notification -> Mono.fromRunnable(() -> {
				if (notification.update() instanceof AgentMessageChunk chunk
						&& chunk.content() instanceof TextContent text) {
					said.add(text.text());
				}
			}))
			.build();
		client.initialize().block(TIMEOUT);

		String session = as(BOB, client.newSession(new NewSessionRequest("/w", List.of()))).block(TIMEOUT)
			.sessionId();
		as(BOB, client.prompt(new PromptRequest(session, List.of(new TextContent("hi"))))).block(TIMEOUT);

		assertThat(said).containsExactly("for bob");
	}

	@Test
	void theConnectionsOfOneFactoryShareTheSessionOwners() {
		WhoAgent bean = new WhoAgent();
		AcpAgentFactory factory = AcpAgentSupport.create(bean)
			.argumentResolver(new NativeIdentityResolver(Badge.class))
			.identityScope(SCOPE)
			.requestTimeout(TIMEOUT)
			.buildFactory();
		AcpAsyncClient first = connectTo(factory);
		AcpAsyncClient second = connectTo(factory);

		String bobs = as(BOB, first.newSession(new NewSessionRequest("/w", List.of()))).block(TIMEOUT).sessionId();
		PromptRequest prompt = new PromptRequest(bobs, List.of(new TextContent("hi")));

		assertThatThrownBy(() -> as(CAROL, second.prompt(prompt)).block(TIMEOUT)).isInstanceOfSatisfying(
				AcpError.class, error -> assertThat(error.getCode()).isEqualTo(AcpErrorCodes.RESOURCE_NOT_FOUND));
		as(BOB, second.prompt(prompt)).block(TIMEOUT);
		assertThat(bean.seen).containsExactly("bob/bob/bob/bob/bob");
	}

	@Test
	void aCustomSessionAccessAdmitsMembers() {
		WhoAgent bean = new WhoAgent();
		AcpSessionAccess members = (sessionId, method, owner, identity) -> true;
		AcpAsyncClient client = connect(AcpAgentSupport.create(bean)
			.argumentResolver(new NativeIdentityResolver(Badge.class))
			.identityScope(SCOPE)
			.sessionOwners(new AcpSessionOwners(members)));

		String bobs = as(BOB, client.newSession(new NewSessionRequest("/w", List.of()))).block(TIMEOUT).sessionId();
		as(CAROL, client.prompt(new PromptRequest(bobs, List.of(new TextContent("hi"))))).block(TIMEOUT);

		assertThat(bean.seen).containsExactly("carol/carol/carol/carol/carol");
	}

	@Test
	void aNativeResolverNeedsAFrameworkType() {
		assertThatThrownBy(() -> new NativeIdentityResolver(Object.class)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new NativeIdentityResolver(Principal.class))
			.isInstanceOf(IllegalArgumentException.class);
	}

	private AcpAsyncClient connectTo(AcpAgentFactory factory) {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		factory.create(pair.agentTransport()).start().block(TIMEOUT);
		closing.add(() -> pair.closeGracefully().block(TIMEOUT));
		AcpAsyncClient client = AcpClient.async(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		client.initialize().block(TIMEOUT);
		return client;
	}

}
