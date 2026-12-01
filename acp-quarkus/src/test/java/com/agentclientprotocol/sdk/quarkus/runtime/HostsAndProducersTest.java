/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.agent.transport.StdioAcpAgentTransport;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransportOptions;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.AcpSessionOwners;
import com.agentclientprotocol.sdk.integration.AcpAgentSettings;
import com.agentclientprotocol.sdk.integration.AcpTransportType;
import com.agentclientprotocol.sdk.quarkus.AcpRuntimeConfig;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The hosts and producers on their own, with the container's part played by the test. */
class HostsAndProducersTest {

	@Test
	void stdioHostStartsTheAgentOnStartupAndClosesItOnceOnShutdown() {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpAgentAssembly assembly = mock(AcpAgentAssembly.class);
		when(assembly.builder()).thenReturn(AcpAgentSupport.create(new PingAgent()));
		when(assembly.settings()).thenReturn(AcpAgentSettings.builder().shutdownOnTransportEnd(false).build());

		AcpStdioAgentHost host = new AcpStdioAgentHost(assembly, pair.agentTransport(), unresolvable());
		assertThat(host.agent()).isNull();
		host.start(null);
		assertThat(host.agent()).isNotNull();

		AcpSyncClient client = AcpClient.sync(pair.clientTransport()).requestTimeout(Duration.ofSeconds(5)).build();
		client.initialize();
		String session = client.newSession(new AcpSchema.NewSessionRequest("/", List.of())).sessionId();
		assertThat(client.prompt(new AcpSchema.PromptRequest(session, List.of(new AcpSchema.TextContent("x"))))
			.stopReason()).isEqualTo(AcpSchema.StopReason.END_TURN);

		host.stop(null);
		host.stop(null);
		client.close();
	}

	@Test
	void stdioTransportProducerMakesTheStdioTransport() {
		assertThat(new AcpStdioTransportProducer().stdioAgentTransport()).isInstanceOf(StdioAcpAgentTransport.class);
	}

	@Test
	void httpHostDrainsTheEndpointOnShutdown() {
		AcpVertxHost route = mock(AcpVertxHost.class);
		com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint endpoint = mock(
				com.agentclientprotocol.sdk.http.server.AcpHttpEndpoint.class);
		when(route.endpoint()).thenReturn(endpoint);
		when(endpoint.options()).thenReturn(StreamableHttpAcpAgentTransportOptions.builder()
			.shutdownTimeout(Duration.ofMillis(10))
			.build());
		when(route.activeConnectionCount()).thenReturn(5);
		// A close that never finishes is given up after the shutdown timeout.
		when(route.closeGracefully()).thenReturn(Mono.never());

		AcpAgentAssembly assembly = mock(AcpAgentAssembly.class);
		AcpHttpAgentHost host = new AcpHttpAgentHost(route, resolvable(assembly));
		assertThat(host.activeConnectionCount()).isEqualTo(5);
		host.stop(null);
		verify(route).closeGracefully();
		// Then the agent bean, once nothing is served on it.
		verify(assembly).closeAgentBean();
	}

	@Test
	void inProcessTheHostInitializesTheApplicationsClientOnceTheAgentHasStarted() {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpAgentAssembly assembly = mock(AcpAgentAssembly.class);
		when(assembly.builder()).thenReturn(AcpAgentSupport.create(new PingAgent()));
		when(assembly.settings())
			.thenReturn(AcpAgentSettings.builder().transport(AcpTransportType.IN_PROCESS).build());
		AcpSyncClient client = AcpClient.sync(pair.clientTransport()).requestTimeout(Duration.ofSeconds(5)).build();
		AcpStdioAgentHost host = new AcpStdioAgentHost(assembly, pair.agentTransport(), resolvable(client));

		host.start(null);

		// Initialized by the host: a session opens at once.
		assertThat(client.newSession(new AcpSchema.NewSessionRequest("/", List.of())).sessionId()).isNotBlank();
		host.stop(null);
		verify(assembly).closeAgentBean();
		client.close();
	}

	@Test
	void anAutoCloseableAgentBeanIsClosedAndAFailureIsOnlyLogged() {
		java.util.concurrent.atomic.AtomicInteger closes = new java.util.concurrent.atomic.AtomicInteger();
		AcpAgentAssembly.closeIfAutoCloseable((AutoCloseable) closes::incrementAndGet);
		AcpAgentAssembly.closeIfAutoCloseable((AutoCloseable) () -> {
			throw new IllegalStateException("cannot close");
		});
		AcpAgentAssembly.closeIfAutoCloseable(new Object());
		assertThat(closes).hasValue(1);
	}

	@Test
	void theInProcessProducerMakesOnePairAndItsTwoSides() {
		AcpRuntimeConfig config = mock(AcpRuntimeConfig.class, Answers.RETURNS_DEEP_STUBS);
		AcpInProcessProducer producer = new AcpInProcessProducer(config);
		InMemoryTransportPair pair = producer.acpInProcessTransportPair();
		assertThat(producer.acpInProcessAgentTransport(pair)).isSameAs(pair.agentTransport());
		assertThat(producer.acpInProcessClientTransport(pair)).isSameAs(pair.clientTransport());

		when(config.client().transport().stdio().command()).thenReturn(Optional.of("some-agent"));
		org.assertj.core.api.Assertions.assertThatThrownBy(producer::acpInProcessTransportPair)
			.hasMessageContaining("remove quarkus.acp.client.transport.*");
	}

	@SuppressWarnings("unchecked")
	static <T> jakarta.enterprise.inject.Instance<T> resolvable(T bean) {
		jakarta.enterprise.inject.Instance<T> instance = mock(jakarta.enterprise.inject.Instance.class);
		when(instance.isResolvable()).thenReturn(true);
		when(instance.get()).thenReturn(bean);
		return instance;
	}

	@Test
	void theSecurityScopeAndASessionCheckAreAppliedWhenThereAreSuchBeans() {
		AcpAgentSupport.Builder builder = mock(AcpAgentSupport.Builder.class);
		assertThat(AcpAgentAssembly.withIdentity(builder, unresolvable(), unresolvable())).isSameAs(builder);
		verify(builder, never()).identityScope(any());
		verify(builder, never()).sessionOwners(any());

		AcpIdentityScope scope = identity -> AcpIdentityScope.Scope.NONE;
		AcpAgentAssembly.withIdentity(builder, resolvable(scope), resolvable(AcpSessionAccess.anyone()));
		verify(builder).identityScope(scope);
		verify(builder).sessionOwners(any(AcpSessionOwners.class));
	}

	@SuppressWarnings("unchecked")
	static <T> jakarta.enterprise.inject.Instance<T> unresolvable() {
		return mock(jakarta.enterprise.inject.Instance.class);
	}

	@Test
	void clientProducersBuildCustomizeAndCloseTheClient() {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		AcpRuntimeConfig config = mock(AcpRuntimeConfig.class, Answers.RETURNS_DEEP_STUBS);
		when(config.client().requestTimeout()).thenReturn(Optional.of(Duration.ofSeconds(1)));
		when(config.client().capabilities().readTextFile()).thenReturn(true);
		when(config.client().transport().type()).thenReturn(Optional.of(AcpTransportType.HTTP));
		when(config.client().transport().websocket().connectTimeout()).thenReturn(Duration.ofSeconds(10));
		when(config.client().transport().http().uri()).thenReturn(Optional.of(java.net.URI.create("http://localhost:9/acp")));
		AcpClientProducers producers = new AcpClientProducers(config, new AcpExecutors(java.util.concurrent.ForkJoinPool.commonPool()));
		assertThat(producers.acpClientTransport()).isNotNull();

		List<String> customized = new java.util.ArrayList<>();
		AcpAsyncClient client = producers.acpAsyncClient(pair.clientTransport(), List.of(), List.of(),
				List.of(spec -> customized.add("first"), spec -> customized.add("second"),
						// serves the file reads the configuration advertises
						spec -> spec.readTextFileHandler(request -> Mono.empty())));
		assertThat(customized).containsExactly("first", "second");
		assertThat(producers.acpSyncClient(client)).isNotNull();
		producers.close(client);
	}

	@Test
	void aCapabilitySettingWithoutItsHandlerFailsNamingTheSetting() {
		AcpRuntimeConfig config = mock(AcpRuntimeConfig.class, Answers.RETURNS_DEEP_STUBS);
		when(config.client().capabilities().readTextFile()).thenReturn(true);
		when(config.client().capabilities().elicitationForm()).thenReturn(true);
		AcpClientProducers producers = new AcpClientProducers(config, new AcpExecutors(java.util.concurrent.ForkJoinPool.commonPool()));

		assertThatThrownBy(
				() -> producers.acpAsyncClient(InMemoryTransportPair.create().clientTransport(), List.of(), List.of(),
						List.of()))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("readTextFileHandler")
			.hasMessageContaining("createElicitationHandler")
			.hasMessageContaining("quarkus.acp.client.capabilities.read-text-file=true")
			.hasMessageContaining("quarkus.acp.client.capabilities.elicitation-form=true")
			.hasMessageNotContaining("elicitation-url");
	}

	@Test
	void anApplicationConsumerReplacesTheDebugLoggingDefault() {
		org.jboss.logmanager.Logger logger = org.jboss.logmanager.LogContext.getLogContext()
			.getLogger(com.agentclientprotocol.sdk.integration.AcpClients.class.getName());
		List<String> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
		java.util.logging.Handler handler = new java.util.logging.Handler() {
			@Override
			public void publish(java.util.logging.LogRecord record) {
				logged.add(String.valueOf(record.getMessage()));
			}

			@Override
			public void flush() {
			}

			@Override
			public void close() {
			}
		};
		handler.setLevel(java.util.logging.Level.ALL);
		java.util.logging.Level level = logger.getLevel();
		logger.setLevel(java.util.logging.Level.FINE);
		logger.addHandler(handler);
		try {
			// Without an application update handler, the default logs each update at DEBUG.
			promptWith(List.of());
			assertThat(logged).anySatisfy(message -> assertThat(message).startsWith("Session update for"));

			// With one, the default is replaced, not run beside it.
			logged.clear();
			List<AcpSchema.SessionNotification> received = new java.util.concurrent.CopyOnWriteArrayList<>();
			promptWith(List.of(spec -> spec.sessionUpdateHandler(notification -> {
				received.add(notification);
				return Mono.empty();
			})));
			assertThat(received).singleElement();
			assertThat(logged).noneSatisfy(message -> assertThat(message).startsWith("Session update for"));
		}
		finally {
			logger.removeHandler(handler);
			logger.setLevel(level);
		}
	}

	/** The client bean, customized, prompts an agent that sends one session update. */
	private static void promptWith(
			List<com.agentclientprotocol.sdk.integration.AcpClientCustomizer> customizers) {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		com.agentclientprotocol.sdk.agent.AcpSyncAgent agent = com.agentclientprotocol.sdk.agent.AcpAgent
			.sync(pair.agentTransport())
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse("session-1", null, null))
			.promptHandler((request, context) -> {
				context.sendMessage("hello");
				return AcpSchema.PromptResponse.endTurn();
			})
			.build();
		agent.start();
		AcpRuntimeConfig config = mock(AcpRuntimeConfig.class, Answers.RETURNS_DEEP_STUBS);
		AcpClientProducers producers = new AcpClientProducers(config, new AcpExecutors(java.util.concurrent.ForkJoinPool.commonPool()));
		AcpSyncClient client = producers.acpSyncClient(producers.acpAsyncClient(pair.clientTransport(), List.of(), List.of(), customizers));
		try {
			client.initialize();
			client.newSession(new AcpSchema.NewSessionRequest("/workspace", List.of()));
			client.prompt(new AcpSchema.PromptRequest("session-1", List.of(new AcpSchema.TextContent("hi"))));
		}
		finally {
			client.close();
			agent.closeGracefully();
		}
	}

	@Test
	void capabilitiesFollowTheConfiguration() {
		AcpRuntimeConfig.Capabilities none = mock(AcpRuntimeConfig.Capabilities.class);
		AcpSchema.ClientCapabilities nothing = AcpSettings.capabilities(none).toClientCapabilities();
		assertThat(nothing.fs().readTextFile()).isFalse();
		assertThat(nothing.terminal()).isFalse();
		assertThat(nothing.elicitation()).isNull();
		assertThat(nothing.session()).isNull();

		AcpRuntimeConfig.Capabilities all = mock(AcpRuntimeConfig.Capabilities.class);
		when(all.readTextFile()).thenReturn(true);
		when(all.writeTextFile()).thenReturn(true);
		when(all.terminal()).thenReturn(true);
		when(all.elicitationForm()).thenReturn(true);
		when(all.booleanConfigOptions()).thenReturn(true);
		AcpSchema.ClientCapabilities everything = AcpSettings.capabilities(all).toClientCapabilities();
		assertThat(everything.fs().writeTextFile()).isTrue();
		assertThat(everything.terminal()).isTrue();
		assertThat(everything.elicitation().form()).isNotNull();
		assertThat(everything.elicitation().url()).isNull();
		assertThat(everything.session()).isEqualTo(AcpSchema.ClientSessionCapabilities.withBooleanConfigOptions());

		when(all.elicitationForm()).thenReturn(false);
		when(all.elicitationUrl()).thenReturn(true);
		assertThat(AcpSettings.capabilities(all).toClientCapabilities().elicitation().url()).isNotNull();
	}

	@AcpAgent
	public static class PingAgent {

		@Prompt
		AcpSchema.PromptResponse prompt() {
			return AcpSchema.PromptResponse.endTurn();
		}

	}

}
