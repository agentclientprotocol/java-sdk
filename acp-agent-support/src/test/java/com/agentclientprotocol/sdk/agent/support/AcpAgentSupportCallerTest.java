/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.agent.support;

import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.support.invocation.AcpInvocationContext;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransport;
import com.agentclientprotocol.sdk.annotation.AcpAgent;
import com.agentclientprotocol.sdk.annotation.ExtRequest;
import com.agentclientprotocol.sdk.annotation.NewSession;
import com.agentclientprotocol.sdk.annotation.Prompt;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.json.TypeRef;
import com.agentclientprotocol.sdk.spec.AcpAgentTransport;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema.JSONRPCMessage;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who a call is for: an {@link AcpCaller} parameter receives the caller the client declared in the
 * request's {@code _meta} (null when it names none), a {@link Principal} parameter the principal of
 * the connection's transport (null in process); a permission request the prompt turn sends carries
 * the turn's caller on the wire, and the client's answer carries its own caller back.
 */
class AcpAgentSupportCallerTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	private static final AcpCaller ALICE = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

	private AcpAgentSupport agentSupport;

	private AcpAsyncClient client;

	@AfterEach
	void tearDown() {
		if (client != null) {
			client.closeGracefully().block(TIMEOUT);
		}
		if (agentSupport != null) {
			agentSupport.close();
		}
	}

	/** What each handler call received, as "method:caller:principal". */
	@AcpAgent
	static class CallerAgent {

		final List<String> calls = new CopyOnWriteArrayList<>();

		@NewSession
		NewSessionResponse newSession(NewSessionRequest request, AcpCaller caller, Principal principal) {
			calls.add("new:" + describe(caller) + ":" + (principal != null ? principal.getName() : "-"));
			return new NewSessionResponse("s1", null, null);
		}

		@Prompt
		PromptResponse prompt(AcpCaller caller, SyncPromptContext context) {
			calls.add("prompt:" + describe(caller));
			return PromptResponse.endTurn();
		}

		@ExtRequest("_test/whoami")
		Map<String, Object> whoami(Map<String, Object> params, AcpCaller caller, Principal principal) {
			return Map.of("caller", describe(caller));
		}

		private static String describe(AcpCaller caller) {
			return caller != null ? caller.id() + "/" + caller.name() + "/" + caller.attributes() : "-";
		}

	}

	@Test
	void aHandlerReceivesTheCallerOfEachRequestAndNoPrincipalInProcess() {
		CallerAgent bean = new CallerAgent();
		client = inProcess(bean, transport -> transport);

		client.newSession(new NewSessionRequest("/w", List.of(), null, BOB.addToMeta(null))).block(TIMEOUT);
		client.prompt(new PromptRequest("s1", List.of(new TextContent("hi")), ALICE.addToMeta(null))).block(TIMEOUT);
		client.prompt(new PromptRequest("s1", List.of(new TextContent("hi")))).block(TIMEOUT);

		assertThat(bean.calls).containsExactly("new:bob/Bob/{role=adjuster}:-", "prompt:alice/Alice/{role=supervisor}",
				"prompt:-");
	}

	@Test
	void anExtensionHandlerReadsTheCallerFromMapParams() {
		client = inProcess(new CallerAgent(), transport -> transport);

		Map<String, Object> named = client.sendExtRequest("_test/whoami", Map.of("_meta", BOB.addToMeta(null)),
				new TypeRef<Map<String, Object>>() {
				}).block(TIMEOUT);
		Map<String, Object> anonymous = client.sendExtRequest("_test/whoami", Map.of("x", 1),
				new TypeRef<Map<String, Object>>() {
				}).block(TIMEOUT);

		assertThat(named).containsEntry("caller", "bob/Bob/{role=adjuster}");
		assertThat(anonymous).containsEntry("caller", "-");
	}

	@Test
	void aHandlerReceivesThePrincipalOfItsTransport() {
		CallerAgent bean = new CallerAgent();
		Principal carol = () -> "carol";
		client = inProcess(bean, transport -> new PrincipalTransport(transport, carol));

		client.newSession(new NewSessionRequest("/w", List.of())).block(TIMEOUT);

		assertThat(bean.calls).containsExactly("new:-:carol");
	}

	/** Bob's turn asks; Alice, a supervisor, answers; the handler learns both, over HTTP and JSON. */
	@AcpAgent
	static class ApprovalAgent {

		final List<String> seen = new CopyOnWriteArrayList<>();

		@Prompt
		PromptResponse prompt(AcpCaller caller, SyncPromptContext context) {
			RequestPermissionResponse answer = context.client()
				.requestPermission(new RequestPermissionRequest(context.getSessionId(),
						new ToolCallUpdate("t1", "Approve the payout", ToolKind.EDIT, ToolCallStatus.PENDING),
						List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE))));
			seen.add("turn:" + caller.id());
			seen.add("answered-by:" + AcpCaller.fromMeta(answer.meta()).map(AcpCaller::id).orElse("-"));
			return PromptResponse.endTurn();
		}

	}

	@Test
	void overHttpThePermissionRequestCarriesTheTurnsCallerAndTheAnswerCarriesTheAnswerers() {
		ApprovalAgent bean = new ApprovalAgent();
		AcpAgentFactory factory = AcpAgentSupport.create(bean).requestTimeout(TIMEOUT).buildFactory();
		StreamableHttpAcpAgentTransport server = new StreamableHttpAcpAgentTransport(0, AcpJsonMapper.createDefault(),
				factory);
		server.start().block(TIMEOUT);
		List<AcpCaller> askedFor = new CopyOnWriteArrayList<>();
		AcpAsyncClient http = AcpClient
			.async(new StreamableHttpAcpClientTransport(URI.create("http://127.0.0.1:" + server.getPort()
					+ StreamableHttpAcpAgentTransport.DEFAULT_ACP_PATH), AcpJsonMapper.createDefault()))
			.requestTimeout(TIMEOUT)
			.requestPermissionHandler(request -> {
				AcpCaller.fromMeta(request.meta()).ifPresent(askedFor::add);
				return Mono.just(new RequestPermissionResponse(new PermissionSelected("allow"), ALICE.addToMeta(null)));
			})
			.build();
		try {
			http.initialize().block(TIMEOUT);
			String sessionId = http.newSession(new NewSessionRequest("/w", List.of())).block(TIMEOUT).sessionId();
			http.prompt(new PromptRequest(sessionId, List.of(new TextContent("pay claim 42")), BOB.addToMeta(null)))
				.block(TIMEOUT);

			assertThat(askedFor).containsExactly(BOB);
			assertThat(bean.seen).containsExactly("turn:bob", "answered-by:alice");
		}
		finally {
			http.closeGracefully().block(TIMEOUT);
			server.closeGracefully().block(TIMEOUT);
		}
	}

	@Test
	void theContextReadsTheCallerFromSchemaRecordsAndMapParamsOnly() {
		Map<String, Object> meta = BOB.addToMeta(null);
		assertThat(context(new PromptRequest("s1", List.of(), meta)).getCaller()).contains(BOB);
		assertThat(context(Map.of("_meta", meta)).getCaller()).contains(BOB);
		assertThat(context(Map.of("_meta", "not an object")).getCaller()).isEmpty();
		assertThat(context(new OwnParams(meta)).getCaller()).isEmpty();
		assertThat(context("text").getCaller()).isEmpty();
		assertThat(context(new PromptRequest("s1", List.of())).getCaller()).isEmpty();

		Principal dave = () -> "dave";
		assertThat(AcpInvocationContext.builder().acpMethod("m").request("r").principal(dave).build().getPrincipal())
			.containsSame(dave);
		assertThat(context("r").getPrincipal()).isEmpty();
	}

	record OwnParams(Map<String, Object> meta) {
	}

	private static AcpInvocationContext context(Object request) {
		return AcpInvocationContext.builder().acpMethod("session/prompt").request(request).build();
	}

	private AcpAsyncClient inProcess(Object bean, Function<AcpAgentTransport, AcpAgentTransport> wrap) {
		InMemoryTransportPair pair = InMemoryTransportPair.create();
		agentSupport = AcpAgentSupport.create(bean)
			.transport(wrap.apply(pair.agentTransport()))
			.requestTimeout(TIMEOUT)
			.build();
		agentSupport.start();
		AcpAsyncClient inProcess = AcpClient.async(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		inProcess.initialize().block(TIMEOUT);
		return inProcess;
	}

	/** An agent transport whose host authenticated a principal, as a network listener's is. */
	private static final class PrincipalTransport implements AcpAgentTransport {

		private final AcpAgentTransport delegate;

		private final Principal principal;

		PrincipalTransport(AcpAgentTransport delegate, Principal principal) {
			this.delegate = delegate;
			this.principal = principal;
		}

		@Override
		public Principal principal() {
			return principal;
		}

		@Override
		public Mono<Void> start(Function<Mono<JSONRPCMessage>, Mono<JSONRPCMessage>> handler) {
			return delegate.start(handler);
		}

		@Override
		public void setExceptionHandler(Consumer<Throwable> handler) {
			delegate.setExceptionHandler(handler);
		}

		@Override
		public Mono<Void> awaitTermination() {
			return delegate.awaitTermination();
		}

		@Override
		public Mono<Void> closeGracefully() {
			return delegate.closeGracefully();
		}

		@Override
		public Mono<Void> sendMessage(JSONRPCMessage message) {
			return delegate.sendMessage(message);
		}

		@Override
		public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
			return delegate.unmarshalFrom(data, typeRef);
		}

		@Override
		public List<Integer> protocolVersions() {
			return delegate.protocolVersions();
		}

	}

}
