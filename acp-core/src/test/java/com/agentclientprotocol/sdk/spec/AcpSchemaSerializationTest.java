/*
 * Copyright 2025-2025 the original author or authors.
 */

package com.agentclientprotocol.sdk.spec;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.AcpTestFixtures;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.json.TypeRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests JSON serialization and deserialization of ACP schema types.
 *
 * <p>
 * Verifies that all ACP protocol types can be correctly serialized to JSON and
 * deserialized back to Java objects with all fields preserved.
 * </p>
 *
 * @author Mark Pollack
 * @author Christian Tzolov
 */
class AcpSchemaSerializationTest {

	private final AcpJsonMapper jsonMapper = AcpJsonMapper.createDefault();

	// ---------------------------
	// Request/Response Serialization
	// ---------------------------

	@Test
	void initializeRequestSerialization() throws IOException {
		AcpSchema.InitializeRequest request = AcpTestFixtures.createInitializeRequest();

		String json = jsonMapper.writeValueAsString(request);
		AcpSchema.InitializeRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.InitializeRequest>() {
				});

		assertThat(deserialized.protocolVersion()).isEqualTo(1);
		assertThat(deserialized.clientCapabilities()).isNotNull();
	}

	@Test
	void initializeResponseSerialization() throws IOException {
		AcpSchema.InitializeResponse response = AcpTestFixtures.createInitializeResponse();

		String json = jsonMapper.writeValueAsString(response);
		AcpSchema.InitializeResponse deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.InitializeResponse>() {
				});

		assertThat(deserialized.protocolVersion()).isEqualTo(1);
		assertThat(deserialized.agentCapabilities()).isNotNull();
		assertThat(deserialized.authMethods()).isEmpty();
	}

	@Test
	void newSessionRequestSerialization() throws IOException {
		AcpSchema.NewSessionRequest request = AcpTestFixtures.createNewSessionRequest();

		String json = jsonMapper.writeValueAsString(request);
		AcpSchema.NewSessionRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.NewSessionRequest>() {
				});

		assertThat(deserialized.cwd()).isEqualTo("/test/workspace");
		assertThat(deserialized.mcpServers()).isEmpty();
	}

	@Test
	void newSessionResponseSerialization() throws IOException {
		AcpSchema.NewSessionResponse response = AcpTestFixtures.createNewSessionResponse();

		String json = jsonMapper.writeValueAsString(response);
		AcpSchema.NewSessionResponse deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.NewSessionResponse>() {
				});

		assertThat(deserialized.sessionId()).isEqualTo("test-session-id");
		assertThat(deserialized.modes()).isNotNull();
	}

	@Test
	void promptRequestSerialization() throws IOException {
		AcpSchema.PromptRequest request = AcpTestFixtures.createPromptRequest();

		String json = jsonMapper.writeValueAsString(request);
		AcpSchema.PromptRequest deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.PromptRequest>() {
		});

		assertThat(deserialized.sessionId()).isEqualTo("test-session-id");
		assertThat(deserialized.prompt()).hasSize(1);
	}

	@Test
	void promptResponseSerialization() throws IOException {
		AcpSchema.PromptResponse response = AcpTestFixtures.createPromptResponse();

		String json = jsonMapper.writeValueAsString(response);
		AcpSchema.PromptResponse deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.PromptResponse>() {
		});

		assertThat(deserialized.stopReason()).isEqualTo(AcpSchema.StopReason.END_TURN);
	}

	// Two turns each from goose, Codex and OpenCode in https://github.com/agentclientprotocol/java-sdk/issues/20.
	@ParameterizedTest
	@ValueSource(strings = {
			"{\"totalTokens\":6685,\"inputTokens\":6680,\"outputTokens\":5}",
			"{\"totalTokens\":6793,\"inputTokens\":6788,\"outputTokens\":5}",
			"{\"totalTokens\":14554,\"inputTokens\":3,\"cachedReadTokens\":0,\"cachedWriteTokens\":14546,"
					+ "\"outputTokens\":5,\"thoughtTokens\":0}",
			"{\"totalTokens\":14578,\"inputTokens\":3,\"cachedReadTokens\":14546,\"cachedWriteTokens\":24,"
					+ "\"outputTokens\":5,\"thoughtTokens\":0}",
			"{\"inputTokens\":20532,\"outputTokens\":2,\"totalTokens\":22612,\"thoughtTokens\":30,\"cachedReadTokens\":2048}",
			"{\"inputTokens\":103,\"outputTokens\":3,\"totalTokens\":22662,\"thoughtTokens\":28,\"cachedReadTokens\":22528}" })
	void promptResponsePreservesUsageFromAgents(String usage) throws IOException {
		String json = """
				{"stopReason":"end_turn","usage":%s}
				""".formatted(usage);
		Map<?, ?> result = jsonMapper.readValue(json, Map.class);
		var response = jsonMapper.convertValue(result, new TypeRef<AcpSchema.PromptResponse>() {
		});

		String serialized = jsonMapper.writeValueAsString(response);
		assertThat(jsonMapper.readValue(serialized, Map.class)).isEqualTo(result);
		assertThat(jsonMapper.readValue(serialized, AcpSchema.PromptResponse.class)).isEqualTo(response);
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"stopReason\":\"end_turn\"}", "{\"stopReason\":\"end_turn\",\"usage\":null}" })
	void promptResponseOmitsMissingOrNullUsage(String json) throws IOException {
		var response = jsonMapper.readValue(json, AcpSchema.PromptResponse.class);

		assertThat(response).isEqualTo(AcpSchema.PromptResponse.endTurn());
		assertThat(jsonMapper.writeValueAsString(response)).isEqualTo("{\"stopReason\":\"end_turn\"}");
	}

	@Test
	void promptResponseRoundTripsAllUsageFieldsAndMetadata() throws IOException {
		String json = """
				{"stopReason":"end_turn","usage":{
				  "totalTokens":18446744073709551615,"inputTokens":9223372036854775807,"outputTokens":5,
				  "thoughtTokens":0,"cachedReadTokens":4294967296,"cachedWriteTokens":24,
				  "_meta":{"provider":"example"}
				},"_meta":{"trace":"t1"}}
				""";
		var usage = new AcpSchema.Usage(new BigInteger("18446744073709551615"), BigInteger.valueOf(Long.MAX_VALUE),
				BigInteger.valueOf(5), BigInteger.ZERO, BigInteger.valueOf(4294967296L), BigInteger.valueOf(24),
				Map.of("provider", "example"));
		var response = jsonMapper.readValue(json, AcpSchema.PromptResponse.class);

		assertThat(response).isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.END_TURN, usage,
				Map.of("trace", "t1")));
		String serialized = jsonMapper.writeValueAsString(response);
		assertThat(jsonMapper.readValue(serialized, Map.class)).isEqualTo(jsonMapper.readValue(json, Map.class));
		assertThat(jsonMapper.readValue(serialized, AcpSchema.PromptResponse.class)).isEqualTo(response);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"false", "[]", "{}",
			"{\"totalTokens\":3,\"inputTokens\":1}",
			"{\"totalTokens\":null,\"inputTokens\":1,\"outputTokens\":2}",
			"{\"totalTokens\":\"3\",\"inputTokens\":1,\"outputTokens\":2}",
			"{\"totalTokens\":3,\"inputTokens\":-1,\"outputTokens\":2}",
			"{\"totalTokens\":3,\"inputTokens\":1,\"outputTokens\":2.5}",
			"{\"totalTokens\":18446744073709551616,\"inputTokens\":1,\"outputTokens\":2}" })
	void invalidUsageLeavesTheRestOfThePromptResponse(String usage) throws IOException {
		String json = """
				{"stopReason":"end_turn","usage":%s,"_meta":{"trace":"t1"}}
				""".formatted(usage);
		var response = jsonMapper.readValue(json, AcpSchema.PromptResponse.class);

		assertThat(response).isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.END_TURN,
				Map.of("trace", "t1")));
	}

	@Test
	void invalidOptionalUsageFieldsAreOmittedIndividually() throws IOException {
		String json = """
				{"stopReason":"end_turn","usage":{
				  "totalTokens":6,"inputTokens":1,"outputTokens":2,"thoughtTokens":-1,
				  "cachedReadTokens":3,"cachedWriteTokens":"0","_meta":[]
				}}
				""";
		var response = jsonMapper.readValue(json, AcpSchema.PromptResponse.class);

		assertThat(response.usage()).isEqualTo(new AcpSchema.Usage(BigInteger.valueOf(6), BigInteger.ONE,
				BigInteger.TWO, null, BigInteger.valueOf(3), null, null));
		assertThat(jsonMapper.writeValueAsString(response)).isEqualTo(
				"{\"stopReason\":\"end_turn\",\"usage\":{\"totalTokens\":6,\"inputTokens\":1,\"outputTokens\":2,\"cachedReadTokens\":3}}");
	}

	@Test
	void legacyPromptResponseConstructorsAndFactoriesLeaveUsageUnset() {
		assertThat(new AcpSchema.PromptResponse(AcpSchema.StopReason.MAX_TOKENS))
			.isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.MAX_TOKENS, null, null));
		Map<String, Object> meta = Map.of("trace", "t1");
		assertThat(new AcpSchema.PromptResponse(AcpSchema.StopReason.END_TURN, meta))
			.isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.END_TURN, null, meta));
		assertThat(AcpSchema.PromptResponse.endTurn())
			.isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.END_TURN, null, null));
		assertThat(AcpSchema.PromptResponse.refusal())
			.isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.REFUSAL, null, null));
		assertThat(AcpSchema.PromptResponse.cancelled())
			.isEqualTo(new AcpSchema.PromptResponse(AcpSchema.StopReason.CANCELLED, null, null));
	}

	@Test
	void cancelNotificationPreservesMetadata() throws IOException {
		String json = """
				{"sessionId":"sess-1","_meta":{"alta":{"sessionGroupAri":"ari:cloud:identity::user/test"}}}
				""";
		AcpSchema.CancelNotification notification = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.CancelNotification>() {
				});

		String serialized = jsonMapper.writeValueAsString(notification);

		assertThat(notification.sessionId()).isEqualTo("sess-1");
		assertThat(serialized).contains("\"_meta\":", "\"sessionGroupAri\":\"ari:cloud:identity::user/test\"");
	}

	@Test
	void legacyCancelNotificationOmitsMetadata() throws IOException {
		String json = jsonMapper.writeValueAsString(new AcpSchema.CancelNotification("sess-1"));

		assertThat(json).isEqualTo("{\"sessionId\":\"sess-1\"}");
	}

	@Test
	void cancelNotificationCanIncludeMetadata() throws IOException {
		Map<String, Object> metadata = Map.of("alta", Map.of("sessionGroupAri", "ari:cloud:identity::user/test"));
		AcpSchema.CancelNotification notification = new AcpSchema.CancelNotification("sess-1", metadata);

		String json = jsonMapper.writeValueAsString(notification);
		AcpSchema.CancelNotification deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.CancelNotification>() {
				});

		assertThat(deserialized.sessionId()).isEqualTo("sess-1");
		assertThat(deserialized.meta()).isEqualTo(metadata);
	}

	// ---------------------------
	// Capabilities Serialization
	// ---------------------------

	@Test
	void clientCapabilitiesSerialization() throws IOException {
		AcpSchema.ClientCapabilities capabilities = AcpTestFixtures.createClientCapabilitiesWithFs();

		String json = jsonMapper.writeValueAsString(capabilities);
		AcpSchema.ClientCapabilities deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ClientCapabilities>() {
				});

		assertThat(deserialized.fs()).isNotNull();
		assertThat(deserialized.fs().readTextFile()).isTrue();
		assertThat(deserialized.fs().writeTextFile()).isTrue();
	}

	@Test
	void agentCapabilitiesSerialization() throws IOException {
		AcpSchema.AgentCapabilities capabilities = AcpTestFixtures.createAgentCapabilitiesWithLoadSession();

		String json = jsonMapper.writeValueAsString(capabilities);
		AcpSchema.AgentCapabilities deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.AgentCapabilities>() {
				});

		assertThat(deserialized.loadSession()).isTrue();
		assertThat(deserialized.mcpCapabilities()).isNotNull();
		assertThat(deserialized.promptCapabilities()).isNotNull();
	}

	// ---------------------------
	// Content Block Serialization
	// ---------------------------

	@Test
	void textContentSerialization() throws IOException {
		AcpSchema.TextContent content = AcpTestFixtures.createTextContent("Hello, world!");

		String json = jsonMapper.writeValueAsString(content);
		AcpSchema.TextContent deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.TextContent>() {
		});

		assertThat(deserialized.text()).isEqualTo("Hello, world!");
		assertThat(deserialized.type()).isEqualTo("text");
	}

	@Test
	void imageContentSerialization() throws IOException {
		AcpSchema.ImageContent content = AcpTestFixtures.createImageContent();

		String json = jsonMapper.writeValueAsString(content);
		AcpSchema.ImageContent deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.ImageContent>() {
		});

		assertThat(deserialized.type()).isEqualTo("image");
		assertThat(deserialized.data()).isEqualTo("base64-encoded-data");
		assertThat(deserialized.mimeType()).isEqualTo("image/png");
	}

	@Test
	void audioContentSerialization() throws IOException {
		AcpSchema.AudioContent content = AcpTestFixtures.createAudioContent();

		String json = jsonMapper.writeValueAsString(content);
		AcpSchema.AudioContent deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.AudioContent>() {
		});

		assertThat(deserialized.type()).isEqualTo("audio");
		assertThat(deserialized.data()).isEqualTo("base64-encoded-data");
		assertThat(deserialized.mimeType()).isEqualTo("audio/wav");
	}

	// ---------------------------
	// JSON-RPC Message Serialization
	// ---------------------------

	@Test
	void jsonRpcRequestSerialization() throws IOException {
		AcpSchema.JSONRPCRequest request = AcpTestFixtures.createJsonRpcRequest("test/method", 1,
				Collections.singletonMap("key", "value"));

		String json = jsonMapper.writeValueAsString(request);
		AcpSchema.JSONRPCRequest deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.JSONRPCRequest>() {
		});

		assertThat(deserialized.jsonrpc()).isEqualTo("2.0");
		assertThat(deserialized.id()).isEqualTo(1);
		assertThat(deserialized.method()).isEqualTo("test/method");
		assertThat(deserialized.params()).isNotNull();
	}

	@Test
	void jsonRpcNotificationSerialization() throws IOException {
		AcpSchema.JSONRPCNotification notification = AcpTestFixtures.createJsonRpcNotification("test/notification",
				Collections.singletonMap("key", "value"));

		String json = jsonMapper.writeValueAsString(notification);
		AcpSchema.JSONRPCNotification deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.JSONRPCNotification>() {
				});

		assertThat(deserialized.jsonrpc()).isEqualTo("2.0");
		assertThat(deserialized.method()).isEqualTo("test/notification");
		assertThat(deserialized.params()).isNotNull();
	}

	@Test
	void jsonRpcResponseSerialization() throws IOException {
		AcpSchema.JSONRPCResponse response = AcpTestFixtures.createJsonRpcResponse(1,
				Collections.singletonMap("result", "success"));

		String json = jsonMapper.writeValueAsString(response);
		AcpSchema.JSONRPCResponse deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.JSONRPCResponse>() {
		});

		assertThat(deserialized.jsonrpc()).isEqualTo("2.0");
		assertThat(deserialized.id()).isEqualTo(1);
		assertThat(deserialized.result()).isNotNull();
		assertThat(deserialized.error()).isNull();
	}

	@Test
	void jsonRpcErrorResponseSerialization() throws IOException {
		AcpSchema.JSONRPCResponse response = AcpTestFixtures.createJsonRpcErrorResponse(1, -32600,
				"Invalid Request");

		String json = jsonMapper.writeValueAsString(response);
		AcpSchema.JSONRPCResponse deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.JSONRPCResponse>() {
		});

		assertThat(deserialized.jsonrpc()).isEqualTo("2.0");
		assertThat(deserialized.id()).isEqualTo(1);
		assertThat(deserialized.result()).isNull();
		assertThat(deserialized.error()).isNotNull();
		assertThat(deserialized.error().code()).isEqualTo(-32600);
		assertThat(deserialized.error().message()).isEqualTo("Invalid Request");
	}

	// ---------------------------
	// Session State Serialization
	// ---------------------------

	@Test
	void sessionModeStateSerialization() throws IOException {
		AcpSchema.SessionModeState state = AcpTestFixtures.createSessionModeState();

		String json = jsonMapper.writeValueAsString(state);
		AcpSchema.SessionModeState deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SessionModeState>() {
				});

		assertThat(deserialized.currentModeId()).isEqualTo("code");
		assertThat(deserialized.availableModes()).hasSize(1);
		assertThat(deserialized.availableModes().get(0).id()).isEqualTo("code");
	}

	// ---------------------------
	// _meta Field Serialization Tests
	// ---------------------------

	@Test
	void initializeRequestWithMetaSerialization() throws IOException {
		Map<String, Object> meta = Map.of("zed.dev/debugMode", true, "custom/version", "1.0.0");
		AcpSchema.InitializeRequest request = new AcpSchema.InitializeRequest(1,
				new AcpSchema.ClientCapabilities(new AcpSchema.FileSystemCapability(true, true), true), null, meta);

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"_meta\"");
		assertThat(json).contains("zed.dev/debugMode");

		AcpSchema.InitializeRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.InitializeRequest>() {
				});

		assertThat(deserialized.meta()).isNotNull();
		assertThat(deserialized.meta()).containsKey("zed.dev/debugMode");
		assertThat(deserialized.meta().get("zed.dev/debugMode")).isEqualTo(true);
		assertThat(deserialized.meta().get("custom/version")).isEqualTo("1.0.0");
	}

	@Test
	void initializeRequestWithoutMetaOmitsField() throws IOException {
		AcpSchema.InitializeRequest request = new AcpSchema.InitializeRequest(1, new AcpSchema.ClientCapabilities());

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).doesNotContain("\"_meta\"");

		AcpSchema.InitializeRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.InitializeRequest>() {
				});
		assertThat(deserialized.meta()).isNull();
	}

	@Test
	void promptRequestWithMetaSerialization() throws IOException {
		Map<String, Object> meta = Map.of("zed.dev/debugMode", true);
		AcpSchema.PromptRequest request = new AcpSchema.PromptRequest("sess_123",
				List.of(new AcpSchema.TextContent("Hello")), meta);

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"_meta\"");

		AcpSchema.PromptRequest deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.PromptRequest>() {
		});

		assertThat(deserialized.meta()).isNotNull();
		assertThat(deserialized.meta().get("zed.dev/debugMode")).isEqualTo(true);
	}

	@Test
	void agentCapabilitiesWithMetaSerialization() throws IOException {
		// Nested _meta object as shown in spec for advertising custom capabilities
		Map<String, Object> zedCapabilities = Map.of("workspace", true, "fileNotifications", true);
		Map<String, Object> meta = Map.of("zed.dev", zedCapabilities);
		AcpSchema.AgentCapabilities caps = new AcpSchema.AgentCapabilities(true, null,
				new AcpSchema.McpCapabilities(true, false),
				new AcpSchema.PromptCapabilities(false, true, true), meta);

		String json = jsonMapper.writeValueAsString(caps);
		assertThat(json).contains("\"_meta\"");
		assertThat(json).contains("zed.dev");

		AcpSchema.AgentCapabilities deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.AgentCapabilities>() {
				});

		assertThat(deserialized.meta()).isNotNull();
		@SuppressWarnings("unchecked")
		Map<String, Object> zedCaps = (Map<String, Object>) deserialized.meta().get("zed.dev");
		assertThat(zedCaps).containsEntry("workspace", true);
		assertThat(zedCaps).containsEntry("fileNotifications", true);
	}

	@Test
	void sessionUpdateWithMetaSerialization() throws IOException {
		Map<String, Object> meta = Map.of("custom/field", "value");
		AcpSchema.AgentMessageChunk update = new AcpSchema.AgentMessageChunk("agent_message_chunk",
				new AcpSchema.TextContent("Hello"), null, meta);

		String json = jsonMapper.writeValueAsString(update);
		assertThat(json).contains("\"_meta\"");

		AcpSchema.AgentMessageChunk deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.AgentMessageChunk>() {
				});

		assertThat(deserialized.meta()).isNotNull();
		assertThat(deserialized.meta().get("custom/field")).isEqualTo("value");
	}

	@Test
	void messageChunkWithMessageIdSerialization() throws IOException {
		AcpSchema.AgentMessageChunk update = new AcpSchema.AgentMessageChunk(new AcpSchema.TextContent("Hello"), "msg-42");

		String json = jsonMapper.writeValueAsString(update);
		assertThat(json).contains("\"messageId\":\"msg-42\"");

		AcpSchema.AgentMessageChunk deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.AgentMessageChunk>() {
				});

		assertThat(deserialized.messageId()).isEqualTo("msg-42");
	}

	@Test
	void messageChunkWithoutMessageIdOmitsField() throws IOException {
		AcpSchema.AgentMessageChunk update = new AcpSchema.AgentMessageChunk(new AcpSchema.TextContent("Hello"));

		String json = jsonMapper.writeValueAsString(update);
		assertThat(json).doesNotContain("messageId");
	}

	@Test
	void newSessionRequestWithAdditionalDirectoriesSerialization() throws IOException {
		AcpSchema.NewSessionRequest request = new AcpSchema.NewSessionRequest("/workspace", Collections.emptyList(),
				List.of("/extra/one", "/extra/two"));

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"additionalDirectories\"");

		AcpSchema.NewSessionRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.NewSessionRequest>() {
				});

		assertThat(deserialized.additionalDirectories()).containsExactly("/extra/one", "/extra/two");
	}

	@Test
	void sessionInfoWithAdditionalDirectoriesSerialization() throws IOException {
		AcpSchema.SessionInfo info = new AcpSchema.SessionInfo("session-1", "/workspace", null, null,
				List.of("/extra"), null);

		String json = jsonMapper.writeValueAsString(info);

		AcpSchema.SessionInfo deserialized = jsonMapper.readValue(json, new TypeRef<AcpSchema.SessionInfo>() {
		});

		assertThat(deserialized.additionalDirectories()).containsExactly("/extra");
	}

	@Test
	void logoutRequestResponseSerialization() throws IOException {
		String reqJson = jsonMapper.writeValueAsString(new AcpSchema.LogoutRequest());
		AcpSchema.LogoutRequest req = jsonMapper.readValue(reqJson, new TypeRef<AcpSchema.LogoutRequest>() {
		});
		assertThat(req).isNotNull();

		String respJson = jsonMapper.writeValueAsString(new AcpSchema.LogoutResponse());
		AcpSchema.LogoutResponse resp = jsonMapper.readValue(respJson, new TypeRef<AcpSchema.LogoutResponse>() {
		});
		assertThat(resp).isNotNull();
	}

	@Test
	void deleteSessionRequestResponseSerialization() throws IOException {
		String reqJson = jsonMapper.writeValueAsString(new AcpSchema.DeleteSessionRequest("session-9"));
		assertThat(reqJson).contains("\"sessionId\":\"session-9\"");
		AcpSchema.DeleteSessionRequest req = jsonMapper.readValue(reqJson,
				new TypeRef<AcpSchema.DeleteSessionRequest>() {
				});
		assertThat(req.sessionId()).isEqualTo("session-9");

		String respJson = jsonMapper.writeValueAsString(new AcpSchema.DeleteSessionResponse());
		AcpSchema.DeleteSessionResponse resp = jsonMapper.readValue(respJson,
				new TypeRef<AcpSchema.DeleteSessionResponse>() {
				});
		assertThat(resp).isNotNull();
	}

	@Test
	void listProvidersResponseSerialization() throws IOException {
		AcpSchema.ProviderInfo provider = new AcpSchema.ProviderInfo("openai", List.of("openai", "azure"), false,
				new AcpSchema.ProviderCurrentConfig("openai", "https://api.openai.com/v1"));
		AcpSchema.ListProvidersResponse response = new AcpSchema.ListProvidersResponse(List.of(provider));

		String json = jsonMapper.writeValueAsString(response);
		assertThat(json).contains("\"providers\"").contains("\"openai\"").contains("\"baseUrl\"");

		AcpSchema.ListProvidersResponse deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ListProvidersResponse>() {
				});

		assertThat(deserialized.providers()).hasSize(1);
		AcpSchema.ProviderInfo p = deserialized.providers().get(0);
		assertThat(p.providerId()).isEqualTo("openai");
		assertThat(p.supported()).containsExactly("openai", "azure");
		assertThat(p.required()).isFalse();
		assertThat(p.current().baseUrl()).isEqualTo("https://api.openai.com/v1");
	}

	@Test
	void setProviderRequestSerialization() throws IOException {
		AcpSchema.SetProviderRequest request = new AcpSchema.SetProviderRequest("main", "anthropic",
				"https://api.anthropic.com", Map.of("x-api-version", "2026-01-01"));

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"providerId\":\"main\"").contains("\"apiType\":\"anthropic\"").contains("\"headers\"");

		AcpSchema.SetProviderRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SetProviderRequest>() {
				});

		assertThat(deserialized.providerId()).isEqualTo("main");
		assertThat(deserialized.apiType()).isEqualTo("anthropic");
		assertThat(deserialized.baseUrl()).isEqualTo("https://api.anthropic.com");
		assertThat(deserialized.headers()).containsEntry("x-api-version", "2026-01-01");
	}

	// The unstable schema (schema.unstable.json) names the provider identifier "providerId" in
	// ProviderInfo, SetProviderRequest and DisableProviderRequest, and requires it.

	@Test
	void providerInfoRoundTripsTheSchemaShape() throws IOException {
		String json = "{\"providerId\":\"openai\",\"supported\":[\"openai\",\"azure\"],\"required\":false,"
				+ "\"current\":{\"apiType\":\"openai\",\"baseUrl\":\"https://api.openai.com/v1\"}}";
		var expected = new AcpSchema.ProviderInfo("openai", List.of("openai", "azure"), false,
				new AcpSchema.ProviderCurrentConfig("openai", "https://api.openai.com/v1"));

		assertThat(jsonMapper.readValue(json, AcpSchema.ProviderInfo.class)).isEqualTo(expected);
		assertThat(jsonMapper.writeValueAsString(expected)).isEqualTo(json);
	}

	@Test
	void setProviderRequestRoundTripsTheSchemaShape() throws IOException {
		String json = "{\"providerId\":\"main\",\"apiType\":\"anthropic\",\"baseUrl\":\"https://api.anthropic.com\","
				+ "\"headers\":{\"x-api-version\":\"2026-01-01\"}}";
		var expected = new AcpSchema.SetProviderRequest("main", "anthropic", "https://api.anthropic.com",
				Map.of("x-api-version", "2026-01-01"));

		assertThat(jsonMapper.readValue(json, AcpSchema.SetProviderRequest.class)).isEqualTo(expected);
		assertThat(jsonMapper.writeValueAsString(expected)).isEqualTo(json);
	}

	@Test
	void disableProviderRequestRoundTripsTheSchemaShape() throws IOException {
		String json = "{\"providerId\":\"openai\"}";
		var expected = new AcpSchema.DisableProviderRequest("openai");

		assertThat(jsonMapper.readValue(json, AcpSchema.DisableProviderRequest.class)).isEqualTo(expected);
		assertThat(jsonMapper.writeValueAsString(expected)).isEqualTo(json);
	}

	// ---------------------------
	// Elicitation Serialization
	// ---------------------------

	@Test
	void elicitationSchemaRoundTrip() throws IOException {
		var schema = new AcpSchema.ElicitationSchema(
				Map.of("name", AcpSchema.StringPropertySchema.text("Your Name"),
						"strategy", AcpSchema.StringPropertySchema.singleSelect("Strategy",
								List.of(new AcpSchema.EnumOption("fast", "Fast"),
										new AcpSchema.EnumOption("safe", "Safe")))),
				List.of("name"));

		String json = jsonMapper.writeValueAsString(schema);
		assertThat(json).contains("\"type\":\"object\"");
		assertThat(json).contains("\"required\"");

		AcpSchema.ElicitationSchema deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ElicitationSchema>() {
				});

		assertThat(deserialized.type()).isEqualTo("object");
		assertThat(deserialized.properties()).hasSize(2);
		assertThat(deserialized.required()).containsExactly("name");
		assertThat(deserialized.properties().get("name")).isInstanceOf(AcpSchema.StringPropertySchema.class);
		assertThat(deserialized.properties().get("strategy")).isInstanceOf(AcpSchema.StringPropertySchema.class);

		AcpSchema.StringPropertySchema strategy = (AcpSchema.StringPropertySchema) deserialized.properties()
				.get("strategy");
		assertThat(strategy.oneOf()).hasSize(2);
		assertThat(strategy.oneOf().get(0).constValue()).isEqualTo("fast");
		assertThat(strategy.oneOf().get(0).title()).isEqualTo("Fast");
	}

	@Test
	void elicitationPropertySchemaPolymorphism() throws IOException {
		// All 5 property types should round-trip correctly
		Map<String, AcpSchema.ElicitationPropertySchema> props = Map.of(
				"text", new AcpSchema.StringPropertySchema("string", "Name", null, "default", null, null,
						null, null, null, null, null),
				"count", new AcpSchema.IntegerPropertySchema("integer", "Count", null, 5L, 1L, 100L),
				"ratio", new AcpSchema.NumberPropertySchema("number", "Ratio", null, 0.5, 0.0, 1.0),
				"agree", new AcpSchema.BooleanPropertySchema("boolean", "Agree?", null, false),
				"tags", new AcpSchema.MultiSelectPropertySchema("array", "Tags", null, null,
						new AcpSchema.UntitledMultiSelectItems("string", List.of("a", "b", "c")),
						null, null, null));

		var schema = new AcpSchema.ElicitationSchema("object", props, null, null, null);
		String json = jsonMapper.writeValueAsString(schema);

		AcpSchema.ElicitationSchema deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ElicitationSchema>() {
				});

		assertThat(deserialized.properties().get("text")).isInstanceOf(AcpSchema.StringPropertySchema.class);
		assertThat(deserialized.properties().get("count")).isInstanceOf(AcpSchema.IntegerPropertySchema.class);
		assertThat(deserialized.properties().get("ratio")).isInstanceOf(AcpSchema.NumberPropertySchema.class);
		assertThat(deserialized.properties().get("agree")).isInstanceOf(AcpSchema.BooleanPropertySchema.class);
		assertThat(deserialized.properties().get("tags")).isInstanceOf(AcpSchema.MultiSelectPropertySchema.class);
	}

	@Test
	void createElicitationRequestFormMode() throws IOException {
		var request = AcpSchema.CreateElicitationRequest.form("sess-1", "Pick a strategy",
				new AcpSchema.ElicitationSchema(Map.of(), null));

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"mode\":\"form\"");
		assertThat(json).contains("\"sessionId\":\"sess-1\"");
		assertThat(json).contains("\"requestedSchema\"");

		AcpSchema.CreateElicitationRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.CreateElicitationRequest>() {
				});

		assertThat(deserialized.mode()).isEqualTo("form");
		assertThat(deserialized.sessionId()).isEqualTo("sess-1");
		assertThat(deserialized.requestedSchema()).isNotNull();
		assertThat(deserialized.url()).isNull();
	}

	@Test
	void createElicitationResponseAccept() throws IOException {
		var response = AcpSchema.CreateElicitationResponse.accept(
				Map.of("strategy", "fast", "count", 3));

		String json = jsonMapper.writeValueAsString(response);

		AcpSchema.CreateElicitationResponse deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.CreateElicitationResponse>() {
				});

		assertThat(deserialized.action()).isEqualTo(AcpSchema.ElicitationAction.ACCEPT);
		assertThat(deserialized.content()).containsEntry("strategy", "fast");
		assertThat(deserialized.content()).containsEntry("count", 3);
	}

	@Test
	void createElicitationResponseDecline() throws IOException {
		var response = AcpSchema.CreateElicitationResponse.decline();
		String json = jsonMapper.writeValueAsString(response);

		AcpSchema.CreateElicitationResponse deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.CreateElicitationResponse>() {
				});

		assertThat(deserialized.action()).isEqualTo(AcpSchema.ElicitationAction.DECLINE);
		assertThat(deserialized.content()).isNull();
	}

	@Test
	void forkSessionRequestRoundTrip() throws IOException {
		var request = new AcpSchema.ForkSessionRequest("sess-parent", "/workspace", List.of());

		String json = jsonMapper.writeValueAsString(request);
		AcpSchema.ForkSessionRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ForkSessionRequest>() {});

		assertThat(deserialized.sessionId()).isEqualTo("sess-parent");
		assertThat(deserialized.cwd()).isEqualTo("/workspace");
	}

	@Test
	void sessionConfigOptionPolymorphism() throws IOException {
		AcpSchema.SessionConfigSelect select = new AcpSchema.SessionConfigSelect(
				"mode", "Mode", "code",
				List.of(new AcpSchema.SessionConfigSelectOption("ask", "Ask"),
						new AcpSchema.SessionConfigSelectOption("code", "Code")));

		String json = jsonMapper.writeValueAsString(select);
		assertThat(json).contains("\"type\":\"select\"");

		AcpSchema.SessionConfigOption deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SessionConfigOption>() {});

		assertThat(deserialized).isInstanceOf(AcpSchema.SessionConfigSelect.class);
		AcpSchema.SessionConfigSelect asSelect = (AcpSchema.SessionConfigSelect) deserialized;
		assertThat(asSelect.currentValue()).isEqualTo("code");
		assertThat(asSelect.options().allOptions()).hasSize(2);
	}

	@Test
	void sessionConfigBooleanRoundTrip() throws IOException {
		AcpSchema.SessionConfigBoolean toggle = new AcpSchema.SessionConfigBoolean(
				"thinking", "Enable Thinking", true);

		String json = jsonMapper.writeValueAsString(toggle);
		AcpSchema.SessionConfigOption deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SessionConfigOption>() {});

		assertThat(deserialized).isInstanceOf(AcpSchema.SessionConfigBoolean.class);
		assertThat(((AcpSchema.SessionConfigBoolean) deserialized).currentValue()).isTrue();
	}

	@Test
	void setSessionConfigOptionRequestSelectMode() throws IOException {
		var request = AcpSchema.SetSessionConfigOptionRequest.select("sess-1", "mode", "code");

		String json = jsonMapper.writeValueAsString(request);
		assertThat(json).contains("\"value\":\"code\"");
		assertThat(json).doesNotContain("\"type\":\"boolean\"");

		AcpSchema.SetSessionConfigOptionRequest deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SetSessionConfigOptionRequest>() {});

		assertThat(deserialized.configId()).isEqualTo("mode");
		assertThat(deserialized.value()).isEqualTo("code");
		assertThat(deserialized.type()).isNull();
	}

	@Test
	void configOptionUpdateAsSessionUpdate() throws IOException {
		var update = new AcpSchema.ConfigOptionUpdate(List.of(new AcpSchema.SessionConfigSelect("mode", "Mode", "code",
						List.of(new AcpSchema.SessionConfigSelectOption("code", "Code")))));

		String json = jsonMapper.writeValueAsString(update);
		AcpSchema.SessionUpdate deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.SessionUpdate>() {});

		assertThat(deserialized).isInstanceOf(AcpSchema.ConfigOptionUpdate.class);
		assertThat(((AcpSchema.ConfigOptionUpdate) deserialized).configOptions()).hasSize(1);
	}

	@Test
	void elicitationCapabilitiesOnClientCapabilities() throws IOException {
		var caps = new AcpSchema.ClientCapabilities(
				new AcpSchema.FileSystemCapability(true, true), true,
				null, null, AcpSchema.ElicitationCapabilities.formOnly(), null);

		String json = jsonMapper.writeValueAsString(caps);
		assertThat(json).contains("\"elicitation\"");

		AcpSchema.ClientCapabilities deserialized = jsonMapper.readValue(json,
				new TypeRef<AcpSchema.ClientCapabilities>() {
				});

		assertThat(deserialized.elicitation()).isNotNull();
		assertThat(deserialized.elicitation().form()).isNotNull();
	}

	@Test
	void metaFieldRoundTripFromGoldenFile() throws IOException {
		// Read golden file and verify round-trip
		String goldenJson = new String(
				getClass().getResourceAsStream("/golden/initialize-request-with-meta.json").readAllBytes());

		AcpSchema.InitializeRequest deserialized = jsonMapper.readValue(goldenJson,
				new TypeRef<AcpSchema.InitializeRequest>() {
				});

		assertThat(deserialized.protocolVersion()).isEqualTo(1);
		assertThat(deserialized.meta()).isNotNull();
		assertThat(deserialized.meta()).containsKey("zed.dev/debugMode");
		assertThat(deserialized.meta().get("zed.dev/debugMode")).isEqualTo(true);
		assertThat(deserialized.meta().get("custom/version")).isEqualTo("1.0.0");
	}

}
