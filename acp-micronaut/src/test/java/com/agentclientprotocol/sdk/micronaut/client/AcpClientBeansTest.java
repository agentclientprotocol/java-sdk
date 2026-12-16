/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.client;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.client.transport.WebSocketAcpClientTransport;
import com.agentclientprotocol.sdk.integration.AcpClientSettings;
import com.agentclientprotocol.sdk.integration.AcpTransportType;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Every {@code acp.client.*} setting binds; the transport is chosen by the documented rule;
 * an application without client settings gets no client.
 */
class AcpClientBeansTest {

	@Test
	void defaultsAndNoClientWithoutTransportSettings() {
		try (ApplicationContext context = ApplicationContext.run()) {
			AcpClientConfiguration config = context.getBean(AcpClientConfiguration.class);
			assertThat(config.getRequestTimeout()).isEqualTo(Duration.ofSeconds(60));
			assertThat(config.getTransport().getType()).isNull();
			assertThat(config.getTransport().getStdio().getCommand()).isNull();
			assertThat(config.getTransport().getStdio().getArgs()).isEmpty();
			assertThat(config.getTransport().getStdio().getEnv()).isEmpty();
			assertThat(config.getTransport().getWebsocket().getUri()).isNull();
			assertThat(config.getTransport().getWebsocket().getConnectTimeout()).isEqualTo(Duration.ofSeconds(10));
			assertThat(config.getTransport().getHttp().getUri()).isNull();
			assertThat(config.getCapabilities().isReadTextFile()).isFalse();
			assertThat(config.getCapabilities().isWriteTextFile()).isFalse();
			assertThat(config.getCapabilities().isTerminal()).isFalse();

			assertThat(context.findBean(AcpClientTransport.class)).isEmpty();
			assertThat(context.findBean(AcpAsyncClient.class)).isEmpty();
			assertThat(context.findBean(AcpSyncClient.class)).isEmpty();
		}
	}

	@Test
	void everySettingBinds() {
		Map<String, Object> properties = Map.ofEntries(Map.entry("acp.client.request-timeout", "45s"),
				Map.entry("acp.client.prompt-timeout", "10m"),
				Map.entry("acp.client.session-setup-timeout", "15m"),
				Map.entry("acp.client.transport.type", "stdio"),
				Map.entry("acp.client.transport.stdio.command", "my-agent"),
				Map.entry("acp.client.transport.stdio.args", List.of("--acp", "--verbose")),
				Map.entry("acp.client.transport.stdio.env.AGENT_MODE", "test"),
				Map.entry("acp.client.transport.websocket.uri", "ws://localhost:9/acp"),
				Map.entry("acp.client.transport.websocket.connect-timeout", "3s"),
				Map.entry("acp.client.transport.websocket.headers.X-Tenant", "acme"),
				Map.entry("acp.client.transport.http.uri", "http://localhost:9/acp"),
				Map.entry("acp.client.transport.http.headers.X-Secret-Key", "key"),
				Map.entry("acp.client.capabilities.read-text-file", "true"),
				Map.entry("acp.client.capabilities.write-text-file", "true"),
				Map.entry("acp.client.capabilities.terminal", "true"));
		try (ApplicationContext context = ApplicationContext.run(properties)) {
			AcpClientConfiguration config = context.getBean(AcpClientConfiguration.class);
			assertThat(config.getRequestTimeout()).isEqualTo(Duration.ofSeconds(45));
			assertThat(config.getPromptTimeout()).isEqualTo(Duration.ofMinutes(10));
			assertThat(config.getSessionSetupTimeout()).isEqualTo(Duration.ofMinutes(15));
			assertThat(config.toSettings().sessionSetupTimeout()).isEqualTo(Duration.ofMinutes(15));
			assertThat(config.getTransport().getType()).isEqualTo(AcpTransportType.STDIO);
			assertThat(config.getTransport().getStdio().getCommand()).isEqualTo("my-agent");
			assertThat(config.getTransport().getStdio().getArgs()).containsExactly("--acp", "--verbose");
			assertThat(config.getTransport().getStdio().getEnv()).containsEntry("AGENT_MODE", "test");
			assertThat(config.getTransport().getWebsocket().getUri()).isEqualTo(URI.create("ws://localhost:9/acp"));
			assertThat(config.getTransport().getWebsocket().getConnectTimeout()).isEqualTo(Duration.ofSeconds(3));
			assertThat(config.getTransport().getHttp().getUri()).isEqualTo(URI.create("http://localhost:9/acp"));
			assertThat(config.toSettings().websocket().headers()).isEqualTo(Map.of("X-Tenant", "acme"));
			assertThat(config.toSettings().http().headers()).isEqualTo(Map.of("X-Secret-Key", "key"));
			assertThat(config.getCapabilities().isReadTextFile()).isTrue();
			assertThat(config.getCapabilities().isWriteTextFile()).isTrue();
			assertThat(config.getCapabilities().isTerminal()).isTrue();

			// the explicit type wins over the URIs also set
			assertThat(context.getBean(AcpClientTransport.class)).isInstanceOf(StdioAcpClientTransport.class);
		}
	}

	/** The capabilities Spring and Quarkus bind too, which this module used to hard-code false. */
	@Test
	void elicitationAndBooleanConfigOptionCapabilitiesBind() {
		try (ApplicationContext context = ApplicationContext.run()) {
			assertThat(context.getBean(AcpClientConfiguration.class).toSettings().capabilities())
				.isEqualTo(AcpClientSettings.Capabilities.NONE);
		}
		Map<String, Object> properties = Map.of("acp.client.capabilities.elicitation-form", "true",
				"acp.client.capabilities.elicitation-url", "true",
				"acp.client.capabilities.boolean-config-options", "true");
		try (ApplicationContext context = ApplicationContext.run(properties)) {
			assertThat(context.getBean(AcpClientConfiguration.class).toSettings().capabilities())
				.isEqualTo(new AcpClientSettings.Capabilities(false, false, false, true, true, true));
		}
		try (ApplicationContext context = ApplicationContext
			.run(Map.of("acp.client.capabilities.elicitation-url", "true"))) {
			AcpClientSettings.Capabilities capabilities = context.getBean(AcpClientConfiguration.class)
				.toSettings()
				.capabilities();
			assertThat(capabilities.elicitationForm()).isFalse();
			assertThat(capabilities.elicitationUrl()).isTrue();
			assertThat(capabilities.booleanConfigOptions()).isFalse();
		}
	}

	@Test
	void theTransportIsInferredFromTheOneSetting() {
		assertThat(transport(Map.of("acp.client.transport.stdio.command", "my-agent")))
			.isInstanceOf(StdioAcpClientTransport.class);
		assertThat(transport(Map.of("acp.client.transport.websocket.uri", "ws://localhost:9/acp")))
			.isInstanceOf(WebSocketAcpClientTransport.class);
		assertThat(transport(Map.of("acp.client.transport.http.uri", "http://localhost:9/acp")))
			.isInstanceOf(StreamableHttpAcpClientTransport.class);
		assertThat(transport(Map.of("acp.client.transport.type", "HTTP", "acp.client.transport.http.uri",
				"http://localhost:9/acp", "acp.client.transport.websocket.uri", "ws://localhost:9/acp")))
			.isInstanceOf(StreamableHttpAcpClientTransport.class);
	}

	@Test
	void ambiguousOrIncompleteTransportSettingsAreErrors() {
		assertThatThrownBy(() -> transport(Map.of("acp.client.transport.http.uri", "http://localhost:9/acp",
				"acp.client.transport.websocket.uri", "ws://localhost:9/acp")))
			.rootCause()
			.hasMessageContaining("Several ACP client transports are configured [WEBSOCKET, HTTP]")
			.hasMessageContaining("acp.client.transport.type");
		assertThatThrownBy(() -> transport(Map.of("acp.client.transport.type", "http"))).rootCause()
			.hasMessageContaining("acp.client.transport.type=http requires acp.client.transport.http.uri");
		assertThatThrownBy(() -> transport(Map.of("acp.client.transport.type", "websocket"))).rootCause()
			.hasMessageContaining("acp.client.transport.type=websocket requires acp.client.transport.websocket.uri");
		assertThatThrownBy(() -> transport(Map.of("acp.client.transport.type", "stdio"))).rootCause()
			.hasMessageContaining("acp.client.transport.type=stdio requires acp.client.transport.stdio.command");
	}

	/** The type binds in any case, as {@code AcpTransportType} reads it everywhere else. */
	@Test
	void theTransportTypeBindsInAnyCase() {
		assertThat(transport(Map.of("acp.client.transport.type", "WebSocket", "acp.client.transport.websocket.uri",
				"ws://localhost:9/acp", "acp.client.transport.http.uri", "http://localhost:9/acp")))
			.isInstanceOf(WebSocketAcpClientTransport.class);
		assertThat(transport(Map.of("acp.client.transport.type", " Http ", "acp.client.transport.http.uri",
				"http://localhost:9/acp")))
			.isInstanceOf(StreamableHttpAcpClientTransport.class);
		assertThat(transport(Map.of("acp.client.transport.type", "StdIO", "acp.client.transport.stdio.command",
				"my-agent")))
			.isInstanceOf(StdioAcpClientTransport.class);
		assertThatThrownBy(() -> transport(Map.of("acp.client.transport.type", "pigeon",
				"acp.client.transport.http.uri", "http://localhost:9/acp")))
			.rootCause()
			.hasMessageContaining("Unknown ACP transport type 'pigeon': use stdio, websocket, http or in-process");
	}

	/**
	 * As in Spring Boot and {@link AcpClientSettings#hasTransport()}: only a type, a command or a
	 * URI asks for a client. Another transport setting alone, such as the WebSocket connect
	 * timeout, creates no client beans.
	 */
	@Test
	void aTransportSettingThatNamesNoAgentCreatesNoClient() {
		for (String key : List.of("acp.client.transport.websocket.connect-timeout",
				"acp.client.transport.stdio.args", "acp.client.transport.stdio.env.AGENT_MODE")) {
			try (ApplicationContext context = ApplicationContext.run(Map.of(key, "1s"))) {
				assertThat(context.findBean(AcpClientTransport.class)).as(key).isEmpty();
				assertThat(context.findBean(AcpAsyncClient.class)).as(key).isEmpty();
				assertThat(context.findBean(AcpSyncClient.class)).as(key).isEmpty();
			}
		}
	}

	@Test
	void oneAsyncClientWithASyncFacadeOverIt() {
		try (ApplicationContext context = ApplicationContext
			.run(Map.of("acp.client.transport.http.uri", "http://localhost:9/acp"))) {
			AcpAsyncClient async = context.getBean(AcpAsyncClient.class);
			assertThat(context.getBean(AcpAsyncClient.class)).isSameAs(async);
			assertThat(context.getBean(AcpSyncClient.class)).isSameAs(context.getBean(AcpSyncClient.class));
		}
	}

	@Test
	void aCapabilitySettingWithoutItsHandlerFailsNamingTheSetting() {
		assertThatThrownBy(() -> {
			try (ApplicationContext context = ApplicationContext.run(Map.of("acp.client.transport.http.uri",
					"http://localhost:9/acp", "acp.client.capabilities.write-text-file", "true"))) {
				context.getBean(AcpAsyncClient.class);
			}
		}).hasStackTraceContaining("writeTextFileHandler")
			.hasStackTraceContaining("The capabilities come from acp.client.capabilities.write-text-file=true:");
	}

	private static AcpClientTransport transport(Map<String, Object> properties) {
		try (ApplicationContext context = ApplicationContext.run(properties)) {
			return context.getBean(AcpClientTransport.class);
		}
	}

}
