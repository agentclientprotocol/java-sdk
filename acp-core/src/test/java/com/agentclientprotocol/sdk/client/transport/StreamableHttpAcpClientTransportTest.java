/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.transport;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.agentclientprotocol.sdk.AcpTestFixtures;
import com.agentclientprotocol.sdk.CapturedLogs;
import com.agentclientprotocol.sdk.error.AcpConnectionException;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link StreamableHttpAcpClientTransport}.
 */
class StreamableHttpAcpClientTransportTest {

	private AcpJsonMapper jsonMapper;

	@BeforeEach
	void setUp() {
		jsonMapper = AcpJsonMapper.createDefault();
	}

	@Test
	void constructorValidatesEndpointUri() {
		assertThatThrownBy(() -> new StreamableHttpAcpClientTransport(null, jsonMapper))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("endpointUri");
	}

	@Test
	void constructorValidatesJsonMapper() {
		assertThatThrownBy(
				() -> new StreamableHttpAcpClientTransport(URI.create("https://localhost:8443/acp"), null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("JsonMapper");
	}

	@Test
	void constructorRejectsNonHttpSchemes() {
		assertThatThrownBy(() -> new StreamableHttpAcpClientTransport(URI.create("ws://localhost:8080/acp"), jsonMapper))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("http or https");
	}

	@Test
	void constructorAcceptsCustomHttpClient() {
		HttpClient httpClient = mock(HttpClient.class);

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);

		assertThat(transport).isNotNull();
	}

	@Test
	void transportOptionsHaveBoundedDefaults() {
		StreamableHttpAcpClientTransportOptions options = StreamableHttpAcpClientTransportOptions.defaults();

		assertThat(options.maxSseStreams()).isEqualTo(64);
		assertThat(options.httpWorkerThreads()).isEqualTo(8);
		assertThat(options.httpSignalThreads()).isEqualTo(4);
		assertThat(options.httpQueueCapacity()).isEqualTo(256);
	}

	@Test
	void transportOptionsBuilderOverridesDefaults() {
		StreamableHttpAcpClientTransportOptions options = StreamableHttpAcpClientTransportOptions.builder()
			.maxSseStreams(16)
			.httpQueueCapacity(32)
			.build();

		assertThat(options.maxSseStreams()).isEqualTo(16);
		assertThat(options.httpWorkerThreads()).isEqualTo(8);
		assertThat(options.httpSignalThreads()).isEqualTo(4);
		assertThat(options.httpQueueCapacity()).isEqualTo(32);
	}

	@Test
	void transportOptionsRejectNonPositiveLimits() {
		assertThatThrownBy(() -> new StreamableHttpAcpClientTransportOptions(0, 8, 4, 256))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("maxSseStreams");
		assertThatThrownBy(() -> new StreamableHttpAcpClientTransportOptions(64, 0, 4, 256))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("httpWorkerThreads");
	}

	@Test
	void rejectsSessionStreamWhenConfiguredSseLimitIsReached() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method()) && request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient,
				new StreamableHttpAcpClientTransportOptions(1, 1, 1, 1));
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();

			assertThatThrownBy(() -> transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(
					AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of())))
				.block())
				.isInstanceOf(AcpConnectionException.class)
				.hasMessage("Maximum active SSE streams exceeded: 1");
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	/**
	 * A server that knows no stream for a session answers its GET with 404, as the RFD's GET
	 * tree says, and the Python server a POST naming it too. The client opens a session's
	 * stream before posting in that session; when the server refuses it, the request is still
	 * posted, on the connection without Acp-Session-Id, and answered there (session/delete of
	 * an unknown session, session/load on a new connection). Before, the request failed
	 * without being sent.
	 */
	@Test
	void aSessionRequestIsPostedWhenTheServerRefusesTheSessionStream() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		List<HttpRequest> posts = new CopyOnWriteArrayList<>();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method()) && request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(response(404, Map.of(), emptyBody()));
			}
			posts.add(request);
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_DELETE, "delete-1",
					new AcpSchema.DeleteSessionRequest("no-such-session")))
				.block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of())))
				.block();

			assertThat(posts).hasSize(2)
				.allSatisfy(post -> assertThat(post.headers().firstValue("Acp-Session-Id")).isEmpty());
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	/**
	 * An SSE event that is no valid JSON-RPC request (here jsonrpc "1.0") is answered as
	 * JSON-RPC 2.0 says, -32600 with the request's id, posted in the scope of the stream it
	 * came on, as the stdio and WebSocket transports answer. Before, the HTTP client only
	 * skipped it and the agent waited for an answer forever.
	 */
	@Test
	void anInvalidRequestOnAStreamIsAnswered() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<String> posted = new LinkedBlockingQueue<>();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			posted.add(bodyOf(request));
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();

			connectionStreamWriter.write(("data: {\"jsonrpc\":\"1.0\",\"id\":\"agent-1\",\"method\":\"fs/read_text_file\"}\n\n")
				.getBytes(StandardCharsets.UTF_8));
			connectionStreamWriter.flush();

			assertThat(posted.poll(5, TimeUnit.SECONDS)).isEqualTo(
					"{\"jsonrpc\":\"2.0\",\"id\":\"agent-1\",\"error\":{\"code\":-32600,\"message\":\"Invalid Request\"}}");
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	/**
	 * An invalid request on an SSE stream is the agent's payload and can carry the user's
	 * data: it is answered -32600, and no log at INFO or above, the default exception
	 * handler's included, quotes it.
	 */
	@Test
	void anInvalidRequestOnAStreamIsNotLoggedAboveDebug() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<String> posted = new LinkedBlockingQueue<>();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			posted.add(bodyOf(request));
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try (CapturedLogs logs = CapturedLogs.open()) {
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();

			connectionStreamWriter.write(("data: {\"id\":\"agent-1\",\"method\":\"session/request_permission\","
					+ "\"params\":{\"sessionId\":\"s\",\"text\":\"SECRET-123\"}}\n\n")
				.getBytes(StandardCharsets.UTF_8));
			connectionStreamWriter.flush();

			assertThat(posted.poll(5, TimeUnit.SECONDS)).contains("-32600");
			assertThat(logs.events()).as("the refusal is logged").isNotEmpty();
			logs.assertNoneAtInfoOrAboveContains("SECRET-123");
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	@Test
	void defaultAcpPathIsCorrect() {
		assertThat(StreamableHttpAcpClientTransport.DEFAULT_ACP_PATH).isEqualTo("/acp");
	}

	@Test
	void initializeRejectsNonResponseBody() throws Exception {
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper,
				initializeHttpClient(new AcpSchema.JSONRPCNotification("session/update", Map.of())));
		transport.setExceptionHandler(error -> {
		});

		assertThatThrownBy(() -> transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE,
				"init-1", AcpTestFixtures.createInitializeRequest())).block())
			.isInstanceOf(AcpConnectionException.class)
			.hasMessage("ACP initialize response was not a JSON-RPC response");
	}

	@Test
	void initializeRejectsResponseWithDifferentId() throws Exception {
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper,
				initializeHttpClient(AcpTestFixtures.createJsonRpcResponse("wrong-id",
						AcpTestFixtures.createInitializeResponse())));
		transport.setExceptionHandler(error -> {
		});

		assertThatThrownBy(() -> transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE,
				"init-1", AcpTestFixtures.createInitializeRequest())).block())
			.isInstanceOf(AcpConnectionException.class)
			.hasMessage("ACP initialize response id did not match initialize request");
	}

	/**
	 * Media types are case-insensitive. The Content-Type check lower-cased with the default
	 * locale, and in Turkish {@code "APPLICATION/JSON".toLowerCase()} is
	 * {@code "applıcatıon/json"} (dotless i), so initialize failed against a server that sent
	 * an upper-case media type.
	 */
	@Test
	void initializeAcceptsUpperCaseContentTypeInTurkishLocale() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		String body = jsonMapper.writeValueAsString(
				AcpTestFixtures.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
		HttpResponse<Object> response = response(200,
				Map.of("Content-Type", "APPLICATION/JSON", "Acp-Connection-Id", "conn-1"), body);
		// The connection stream stays open: one that ends at once makes the transport give up
		// on it and terminate, which can beat the initialize response into the inbound stream.
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			return CompletableFuture.completedFuture(response);
		});
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		transport.setExceptionHandler(error -> {
		});

		Locale defaultLocale = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		try {
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
		}
		finally {
			Locale.setDefault(defaultLocale);
			transport.close();
			connectionStreamWriter.close();
		}
	}

	@Test
	void concurrentSessionLoadsReuseInFlightSessionStreamOpen() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		AtomicInteger sessionGetCount = new AtomicInteger();
		CountDownLatch sessionGetStarted = new CountDownLatch(1);
		CompletableFuture<HttpResponse<InputStream>> sessionStreamResponse = new CompletableFuture<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				sessionGetCount.incrementAndGet();
				sessionGetStarted.countDown();
				return sessionStreamResponse;
			}
			if ("POST".equals(request.method())) {
				return CompletableFuture.completedFuture(response(202, Map.of(), null));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();

			CompletableFuture<Void> loads = Mono.when(
					transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
							new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of()))),
					transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-2",
							new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of()))))
				.toFuture();

			assertThat(sessionGetStarted.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(sessionGetCount).hasValue(1);

			sessionStreamResponse.complete(response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			loads.get(1, TimeUnit.SECONDS);
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	@Test
	void sessionNewResponseDoesNotBlockConnectionReaderWhileSessionStreamOpens() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		CompletableFuture<HttpResponse<InputStream>> sessionStreamResponse = new CompletableFuture<>();
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				return sessionStreamResponse;
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace")))
				.block();
			transport.sendMessage(new AcpSchema.JSONRPCRequest(AcpSchema.JSONRPC_VERSION, "ping-1",
					"extension/ping", Map.of()))
				.block();

			writeSse(connectionStreamWriter,
					AcpTestFixtures.createJsonRpcResponse("new-1",
							new AcpSchema.NewSessionResponse("sess-1", null, null)));
			writeSse(connectionStreamWriter, AcpTestFixtures.createJsonRpcResponse("ping-1", Map.of()));

			assertThat(awaitResponse(inboundMessages, "ping-1")).isNotNull();
			assertThat(inboundMessages.stream()
				.filter(AcpSchema.JSONRPCResponse.class::isInstance)
				.map(AcpSchema.JSONRPCResponse.class::cast)
				.noneMatch(response -> "new-1".equals(response.id()))).isTrue();

			sessionStreamResponse.complete(response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			assertThat(awaitResponse(inboundMessages, "new-1")).isNotNull();
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}
	}

	@Test
	void sessionNewErrorResponseIsDeliveredWithoutOpeningSessionStream() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		AtomicInteger sessionGetCount = new AtomicInteger();
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				sessionGetCount.incrementAndGet();
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace")))
				.block();
			writeSse(connectionStreamWriter,
					new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "new-1", null,
							new AcpSchema.JSONRPCError(-32000, "agent rejected session", null)));

			AcpSchema.JSONRPCResponse response = awaitResponse(inboundMessages, "new-1");
			assertThat(response.error()).isNotNull();
			assertThat(response.error().message()).isEqualTo("agent rejected session");
			assertThat(sessionGetCount).hasValue(0);
		}
		finally {
			connectionStreamWriter.close();
			transport.close();
		}
	}

	@Test
	void sessionNewResponseWithoutSessionIdIsAnsweredAsAnInternalError() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		AtomicInteger sessionGetCount = new AtomicInteger();
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				sessionGetCount.incrementAndGet();
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace")))
				.block();
			writeSse(connectionStreamWriter,
					new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "new-1", Map.of(), null));

			AcpSchema.JSONRPCResponse response = awaitResponse(inboundMessages, "new-1");
			assertThat(response.error()).isNotNull();
			assertThat(response.error().code()).isEqualTo(-32603);
			assertThat(response.error().message()).isEqualTo("session/new response missing sessionId");
			assertThat(sessionGetCount).hasValue(0);
		}
		finally {
			connectionStreamWriter.close();
			transport.close();
		}
	}

	@Test
	void concurrentSessionSseEventsAreSerializedIntoInboundSink() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		Map<String, PipedOutputStream> sessionWriters = new ConcurrentHashMap<>();
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				String sessionId = request.headers().firstValue("Acp-Session-Id").orElseThrow();
				try {
					PipedInputStream sessionBody = new PipedInputStream(16 * 1024);
					PipedOutputStream writer = new PipedOutputStream(sessionBody);
					sessionWriters.put(sessionId, writer);
					return CompletableFuture.completedFuture(
							response(200, Map.of("Content-Type", "text/event-stream"), sessionBody));
				}
				catch (Exception e) {
					CompletableFuture<HttpResponse<InputStream>> failed = new CompletableFuture<>();
					failed.completeExceptionally(e);
					return failed;
				}
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace/one", List.of())))
				.block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-2",
					new AcpSchema.LoadSessionRequest("sess-2", "/workspace/two", List.of())))
				.block();

			Future<?> first = executor.submit(() -> {
				writeSessionUpdates(sessionWriters.get("sess-1"), "sess-1", 50);
				return null;
			});
			Future<?> second = executor.submit(() -> {
				writeSessionUpdates(sessionWriters.get("sess-2"), "sess-2", 50);
				return null;
			});
			first.get(1, TimeUnit.SECONDS);
			second.get(1, TimeUnit.SECONDS);

			awaitNotifications(inboundMessages, 100);
		}
		finally {
			sessionWriters.values().forEach(writer -> {
				try {
					writer.close();
				}
				catch (Exception ignored) {
				}
			});
			executor.shutdownNow();
			transport.close();
			connectionStreamWriter.close();
		}
	}

	/**
	 * A malformed SSE event is skipped and reported to the exception handler, as the other
	 * transports report one. It is not answered: an SSE stream has no reply channel.
	 */
	@Test
	void malformedSseEventIsReportedAndDoesNotStopConnectionReader() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		List<Throwable> reported = new CopyOnWriteArrayList<>();
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(reported::add);
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			writeRawSse(connectionStreamWriter, "{ nope");
			transport.sendMessage(new AcpSchema.JSONRPCRequest(AcpSchema.JSONRPC_VERSION, "ping-1",
					"extension/ping", Map.of()))
				.block();
			writeSse(connectionStreamWriter, AcpTestFixtures.createJsonRpcResponse("ping-1", Map.of()));

			assertThat(awaitResponse(inboundMessages, "ping-1")).isNotNull();
			assertThat(reported).hasSize(1);
		}
		finally {
			connectionStreamWriter.close();
			transport.close();
		}
	}

	/** JSON-RPC's answer to a request the agent could not parse carries "id": null. */
	@Test
	void responseWithNullIdIsDeliveredAndTheReaderContinues() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(new AcpSchema.JSONRPCRequest(AcpSchema.JSONRPC_VERSION, "ping-1",
					"extension/ping", Map.of()))
				.block();
			writeRawSse(connectionStreamWriter,
					"{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Parse error\"}}");
			writeSse(connectionStreamWriter, AcpTestFixtures.createJsonRpcResponse("ping-1", Map.of()));

			AcpSchema.JSONRPCMessage first = inboundMessages.poll(2, TimeUnit.SECONDS);
			assertThat(first).isInstanceOfSatisfying(AcpSchema.JSONRPCResponse.class, nullId -> {
				assertThat(nullId.id()).isNull();
				assertThat(nullId.error()).isNotNull();
			});
			assertThat(awaitResponse(inboundMessages, "ping-1")).isNotNull();
		}
		finally {
			connectionStreamWriter.close();
			transport.close();
		}
	}

	@Test
	void connectionSseClosureTerminatesTransport() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
		// The first stream ends once initialize has completed; ended at once, the transport
		// could give up on it before delivering the initialize response.
		PipedInputStream firstConnectionStreamBody = new PipedInputStream();
		PipedOutputStream firstConnectionStreamWriter = new PipedOutputStream(firstConnectionStreamBody);
		AtomicInteger connectionGets = new AtomicInteger();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())) {
				InputStream body = connectionGets.incrementAndGet() == 1 ? firstConnectionStreamBody : emptyBody();
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), body));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(errors::add);
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			firstConnectionStreamWriter.close();

			Throwable error = errors.poll(2, TimeUnit.SECONDS);
			assertThat(error).isInstanceOf(AcpConnectionException.class)
				.hasMessageContaining("SSE stream closed unexpectedly: RouteScope[kind=CONNECTION");
			assertThatThrownBy(() -> transport.sendMessage(new AcpSchema.JSONRPCRequest(AcpSchema.JSONRPC_VERSION,
					"ping-1", "extension/ping", Map.of())).block())
				.isInstanceOf(AcpConnectionException.class)
				.hasMessageContaining("Transport is closing");
		}
		finally {
			transport.close();
		}
	}

	@Test
	void reopensClosedSessionSseBeforePostingNextSessionRequest() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		PipedInputStream reopenedSessionStreamBody = new PipedInputStream();
		PipedOutputStream reopenedSessionStreamWriter = new PipedOutputStream(reopenedSessionStreamBody);
		AtomicInteger sessionGetCount = new AtomicInteger();
		BlockingQueue<String> requestOrder = new LinkedBlockingQueue<>();

		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method())
					&& request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"),
						initializeResponse));
			}
			if ("GET".equals(request.method())
					&& request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				int getNumber = sessionGetCount.incrementAndGet();
				requestOrder.add("GET-" + getNumber);
				InputStream body = getNumber == 1 ? emptyBody() : reopenedSessionStreamBody;
				return CompletableFuture.completedFuture(response(200, Map.of("Content-Type", "text/event-stream"), body));
			}
			requestOrder.add("POST-" + request.headers().firstValue("Acp-Session-Id").orElse("connection"));
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});

		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of())))
				.block();

			awaitSessionSseClosure();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_PROMPT, "prompt-1",
					AcpTestFixtures.createPromptRequest("sess-1", "hello")))
				.block();

			assertThat(requestOrder).containsSubsequence("GET-2", "POST-sess-1");
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
			reopenedSessionStreamWriter.close();
		}
	}

	/**
	 * Builds a mocked HttpClient that answers initialize, hands out the given connection
	 * stream body, and one piped body per session GET (recorded in {@code sessionWriters}).
	 */
	private HttpClient twoStreamHttpClient(PipedInputStream connectionStreamBody,
			Map<String, PipedOutputStream> sessionWriters) {
		return twoStreamHttpClient(connectionStreamBody, sessionWriters, new java.util.concurrent.CopyOnWriteArrayList<>());
	}

	private HttpClient twoStreamHttpClient(PipedInputStream connectionStreamBody,
			Map<String, PipedOutputStream> sessionWriters, List<String> sessionGets) {
		HttpClient httpClient = mock(HttpClient.class);
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method()) && request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			if ("GET".equals(request.method())) {
				String sessionId = request.headers().firstValue("Acp-Session-Id").orElseThrow();
				sessionGets.add(sessionId);
				PipedInputStream sessionBody = new PipedInputStream(16 * 1024);
				sessionWriters.put(sessionId, new PipedOutputStream(sessionBody));
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), sessionBody));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});
		return httpClient;
	}

	/**
	 * The Rust server answers session/load on the session stream; the RFD and TypeScript
	 * use the connection stream. The reply is ours by id, so it is delivered either way.
	 */
	@Test
	void loadSessionResponseArrivingOnTheSessionStreamIsDelivered() throws Exception {
		Map<String, PipedOutputStream> sessionWriters = new ConcurrentHashMap<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, twoStreamHttpClient(connectionStreamBody, sessionWriters));
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest())).block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of()))).block();
			writeSse(sessionWriters.get("sess-1"), new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "load-1",
					new AcpSchema.LoadSessionResponse(null, null), null));

			AcpSchema.JSONRPCResponse response = awaitResponse(inboundMessages, "load-1");
			assertThat(response.error()).as("delivered although it arrived on the session stream").isNull();
		}
		finally {
			connectionStreamWriter.close();
			sessionWriters.values().forEach(writer -> {
				try {
					writer.close();
				}
				catch (Exception ignored) {
				}
			});
			transport.close();
		}
	}

	@Test
	void promptResponseArrivingOnTheConnectionStreamIsDelivered() throws Exception {
		Map<String, PipedOutputStream> sessionWriters = new ConcurrentHashMap<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, twoStreamHttpClient(connectionStreamBody, sessionWriters));
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest())).block();
			awaitResponse(inboundMessages, "init-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace"))).block();
			writeSse(connectionStreamWriter, new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "new-1",
					new AcpSchema.NewSessionResponse("sess-1", null, null), null));
			awaitResponse(inboundMessages, "new-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_PROMPT, "prompt-1",
					new AcpSchema.PromptRequest("sess-1", List.of(new AcpSchema.TextContent("hello"))))).block();
			// The wrong stream, deliberately.
			writeSse(connectionStreamWriter, new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "prompt-1",
					AcpSchema.PromptResponse.endTurn(), null));

			AcpSchema.JSONRPCResponse response = awaitResponse(inboundMessages, "prompt-1");
			assertThat(response.error()).as("delivered although it arrived on the connection stream").isNull();
		}
		finally {
			connectionStreamWriter.close();
			sessionWriters.values().forEach(writer -> {
				try {
					writer.close();
				}
				catch (Exception ignored) {
				}
			});
			transport.close();
		}
	}

	/**
	 * Servers allow one receiver per stream; the TypeScript and Rust servers answer a second
	 * GET with 409. session/load for a session whose stream is open must not open another.
	 */
	@Test
	void loadingASessionWhoseStreamIsOpenDoesNotOpenItAgain() throws Exception {
		Map<String, PipedOutputStream> sessionWriters = new ConcurrentHashMap<>();
		List<String> sessionGets = new java.util.concurrent.CopyOnWriteArrayList<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		BlockingQueue<AcpSchema.JSONRPCMessage> inboundMessages = new LinkedBlockingQueue<>();
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper,
				twoStreamHttpClient(connectionStreamBody, sessionWriters, sessionGets));
		try {
			transport.connect(message -> message.doOnNext(inboundMessages::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest())).block();
			awaitResponse(inboundMessages, "init-1");
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace"))).block();
			writeSse(connectionStreamWriter, new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "new-1",
					new AcpSchema.NewSessionResponse("sess-1", null, null), null));
			awaitResponse(inboundMessages, "new-1");
			assertThat(sessionGets).containsExactly("sess-1");

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_LOAD, "load-1",
					new AcpSchema.LoadSessionRequest("sess-1", "/workspace", List.of()))).block();
			writeSse(connectionStreamWriter, new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "load-1",
					new AcpSchema.LoadSessionResponse(null, null), null));
			awaitResponse(inboundMessages, "load-1");

			assertThat(sessionGets).as("no second GET for an open session stream").containsExactly("sess-1");
		}
		finally {
			connectionStreamWriter.close();
			sessionWriters.values().forEach(writer -> {
				try {
					writer.close();
				}
				catch (Exception ignored) {
				}
			});
			transport.close();
		}
	}

	/**
	 * Over http:// a server that does not speak h2c must not keep receiving Upgrade headers:
	 * the TypeScript example server routes any request carrying one to its WebSocket handler
	 * and answers 405. After a probe that comes back on HTTP/1.1, every request is pinned.
	 */
	@Test
	void cleartextServerWithoutH2cGetsPlainHttp11Requests() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		when(httpClient.version()).thenReturn(HttpClient.Version.HTTP_2);
		List<HttpRequest> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
		// The first connection stream ends once initialize has completed; ended at once, the
		// transport could give up on it before delivering the initialize response.
		PipedInputStream firstConnectionStreamBody = new PipedInputStream();
		PipedOutputStream firstConnectionStreamWriter = new PipedOutputStream(firstConnectionStreamBody);
		AtomicInteger connectionGets = new AtomicInteger();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			requests.add(request);
			if ("GET".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				HttpResponse<Object> probe = response(400, Map.of(), null);
				when(probe.version()).thenReturn(HttpClient.Version.HTTP_1_1);
				return CompletableFuture.completedFuture(probe);
			}
			String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
				.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
			if ("POST".equals(request.method())) {
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			InputStream body = connectionGets.incrementAndGet() == 1 ? firstConnectionStreamBody : emptyBody();
			return CompletableFuture.completedFuture(
					response(200, Map.of("Content-Type", "text/event-stream"), body));
		});
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("http://localhost:8080/acp"), jsonMapper, httpClient);
		transport.setExceptionHandler(error -> {
		});
		try {
			transport.connect(message -> message.then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest())).block();

			// End the connection stream: the client reconnects until it gives up. Reconnects
			// must be pinned too.
			firstConnectionStreamWriter.close();
			transport.awaitTermination().onErrorResume(error -> Mono.empty()).block(Duration.ofSeconds(5));
			List<HttpRequest> seen = List.copyOf(requests);
			assertThat(connectionGets).as("the connection stream was reopened").hasValueGreaterThan(1);
			assertThat(seen.get(0).method()).as("the probe").isEqualTo("GET");
			assertThat(seen.get(0).headers().firstValue("Acp-Connection-Id")).isEmpty();
			assertThat(seen.subList(1, seen.size()))
				.as("every request after the probe is pinned to HTTP/1.1")
				.isNotEmpty()
				.allMatch(request -> request.version().equals(java.util.Optional.of(HttpClient.Version.HTTP_1_1)));
		}
		finally {
			transport.close();
		}
	}

	@Test
	void initializeRequiresConnectionIdHeader() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		String body = jsonMapper.writeValueAsString(
				AcpTestFixtures.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
		HttpResponse<Object> noConnectionId = response(200, Map.of("Content-Type", "application/json"), body);
		when(httpClient.sendAsync(any(), any())).thenReturn(CompletableFuture.completedFuture(noConnectionId));
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		transport.setExceptionHandler(error -> {
		});

		assertThatThrownBy(() -> transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE,
				"init-1", AcpTestFixtures.createInitializeRequest())).block())
			.isInstanceOf(AcpConnectionException.class)
			.hasMessageContaining("Acp-Connection-Id");
	}

	/**
	 * The server closed the connection stream once (backpressure, a proxy restart). The
	 * client reconnects, and a response the server sends afterwards is delivered: its
	 * mailbox kept it.
	 */
	@Test
	void droppedConnectionStreamIsReconnectedAndLaterResponsesArrive() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		AtomicInteger connectionGets = new AtomicInteger();
		PipedInputStream secondBody = new PipedInputStream();
		PipedOutputStream secondWriter = new PipedOutputStream(secondBody);
		BlockingQueue<AcpSchema.JSONRPCMessage> inbound = new LinkedBlockingQueue<>();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("POST".equals(request.method()) && request.headers().firstValue("Acp-Connection-Id").isEmpty()) {
				String init = jsonMapper.writeValueAsString(AcpTestFixtures.createJsonRpcResponse("init-1",
						AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), init));
			}
			if ("GET".equals(request.method()) && request.headers().firstValue("Acp-Session-Id").isEmpty()) {
				// First connection stream ends at once; the reconnect gets a live one.
				InputStream body = connectionGets.incrementAndGet() == 1 ? emptyBody() : secondBody;
				return CompletableFuture.completedFuture(response(200, Map.of("Content-Type", "text/event-stream"), body));
			}
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), new PipedInputStream(1024)));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient);
		try {
			transport.connect(message -> message.doOnNext(inbound::add).then(Mono.empty())).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest())).block();
			awaitResponse(inbound, "init-1");

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (connectionGets.get() < 2 && System.nanoTime() < deadline) {
				Thread.sleep(20);
			}
			assertThat(connectionGets.get()).as("the connection stream was reopened").isGreaterThanOrEqualTo(2);

			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest("/workspace"))).block();
			writeSse(secondWriter, new AcpSchema.JSONRPCResponse(AcpSchema.JSONRPC_VERSION, "new-1",
					new AcpSchema.NewSessionResponse("sess-1", null, null), null));
			assertThat(awaitResponse(inbound, "new-1").error()).isNull();
		}
		finally {
			secondWriter.close();
			transport.close();
		}
	}

	private void awaitSessionSseClosure() throws InterruptedException {
		Thread.sleep(100);
	}

	private void writeSessionUpdates(PipedOutputStream writer, String sessionId, int count) throws Exception {
		for (int i = 0; i < count; i++) {
			writeSse(writer, new AcpSchema.JSONRPCNotification(AcpSchema.METHOD_SESSION_UPDATE,
					new AcpSchema.SessionNotification(sessionId,
							new AcpSchema.AgentMessageChunk(new AcpSchema.TextContent(sessionId + "-" + i)))));
		}
	}

	private void writeSse(PipedOutputStream writer, AcpSchema.JSONRPCMessage message) throws Exception {
		writer.write(("data: " + jsonMapper.writeValueAsString(message) + "\n\n").getBytes(StandardCharsets.UTF_8));
		writer.flush();
	}

	private void writeRawSse(PipedOutputStream writer, String data) throws Exception {
		writer.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
		writer.flush();
	}

	private AcpSchema.JSONRPCResponse awaitResponse(BlockingQueue<AcpSchema.JSONRPCMessage> messages, Object id)
			throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		while (System.nanoTime() < deadline) {
			AcpSchema.JSONRPCMessage message = messages.poll(50, TimeUnit.MILLISECONDS);
			if (message instanceof AcpSchema.JSONRPCResponse response && id.equals(response.id())) {
				return response;
			}
		}
		throw new AssertionError("Timed out waiting for response " + id);
	}

	private void awaitNotifications(BlockingQueue<AcpSchema.JSONRPCMessage> messages, int expected) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		int count = 0;
		while (System.nanoTime() < deadline) {
			AcpSchema.JSONRPCMessage message = messages.poll(50, TimeUnit.MILLISECONDS);
			if (message instanceof AcpSchema.JSONRPCNotification notification
					&& AcpSchema.METHOD_SESSION_UPDATE.equals(notification.method())) {
				count++;
				if (count == expected) {
					return;
				}
			}
		}
		throw new AssertionError("Timed out waiting for " + expected + " notifications; received " + count);
	}

	/** The body a request publishes, read synchronously. */
	private static String bodyOf(HttpRequest request) {
		HttpRequest.BodyPublisher publisher = request.bodyPublisher().orElseThrow();
		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
		CountDownLatch done = new CountDownLatch(1);
		publisher.subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {

			@Override
			public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
				subscription.request(Long.MAX_VALUE);
			}

			@Override
			public void onNext(java.nio.ByteBuffer item) {
				byte[] chunk = new byte[item.remaining()];
				item.get(chunk);
				bytes.write(chunk, 0, chunk.length);
			}

			@Override
			public void onError(Throwable throwable) {
				done.countDown();
			}

			@Override
			public void onComplete() {
				done.countDown();
			}

		});
		try {
			done.await(5, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return bytes.toString(StandardCharsets.UTF_8);
	}

	/**
	 * The JDK's HttpClient has no default headers, so before the request customizer there was
	 * no way to send an API key or a bearer token to an agent behind authentication. Every
	 * request passes through it, it is read again for each one (a refreshed token reaches the
	 * next request), and the transport's own headers replace any the customizer set.
	 */
	@Test
	void theRequestCustomizerReachesEveryRequestWithoutOverridingProtocolHeaders() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		List<HttpRequest> sent = new CopyOnWriteArrayList<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		CountDownLatch connectionStreamOpened = new CountDownLatch(1);
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			sent.add(request);
			if ("POST".equals(request.method()) && sent.size() == 1) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method())) {
				connectionStreamOpened.countDown();
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});
		AtomicReference<String> token = new AtomicReference<>("first");
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient)
			.requestCustomizer(builder -> builder.header("Authorization", "Bearer " + token.get())
				.header("Acp-Connection-Id", "forged")
				.header("Accept", "text/plain"));
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			assertThat(connectionStreamOpened.await(1, TimeUnit.SECONDS)).isTrue();

			token.set("second");
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest()))
				.block();
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}

		assertThat(sent).extracting(HttpRequest::method).containsExactly("POST", "GET", "POST", "DELETE");
		assertThat(sent).allSatisfy(request -> assertThat(request.headers().allValues("Authorization")).hasSize(1));
		assertThat(sent.get(0).headers().allValues("Authorization")).containsExactly("Bearer first");
		assertThat(sent.get(2).headers().allValues("Authorization")).containsExactly("Bearer second");
		// The bootstrap POST has no connection yet; every later request names the real one.
		assertThat(sent.get(0).headers().allValues("Acp-Connection-Id")).isEmpty();
		assertThat(sent.subList(1, 4))
			.allSatisfy(request -> assertThat(request.headers().allValues("Acp-Connection-Id")).containsExactly("conn-1"));
		assertThat(sent.get(0).headers().allValues("Accept")).containsExactly("application/json");
		assertThat(sent.get(1).headers().allValues("Accept")).containsExactly("text/event-stream");
	}

	/**
	 * {@code header} is the plain way to authenticate: a fixed value and a supplier reach every
	 * request, the supplier is read for each one, a name set again (in any case) is sent once
	 * with its last value, and the request customizer runs after them and may replace one.
	 */
	@Test
	void headersReachEveryRequestAndASupplierIsReadForEach() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		List<HttpRequest> sent = new CopyOnWriteArrayList<>();
		PipedInputStream connectionStreamBody = new PipedInputStream();
		PipedOutputStream connectionStreamWriter = new PipedOutputStream(connectionStreamBody);
		CountDownLatch connectionStreamOpened = new CountDownLatch(1);
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			sent.add(request);
			if ("POST".equals(request.method()) && sent.size() == 1) {
				String initializeResponse = jsonMapper.writeValueAsString(AcpTestFixtures
					.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
				return CompletableFuture.completedFuture(response(200,
						Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), initializeResponse));
			}
			if ("GET".equals(request.method())) {
				connectionStreamOpened.countDown();
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), connectionStreamBody));
			}
			return CompletableFuture.completedFuture(response(202, Map.of(), null));
		});
		AtomicReference<String> token = new AtomicReference<>("first");
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient)
			.header("x-secret-key", "old")
			.headers(Map.of("X-Secret-Key", "key", "X-Tenant", "acme"))
			.header("Authorization", () -> "Bearer " + token.get())
			.requestCustomizer(builder -> builder.setHeader("X-Tenant", "replaced"));
		try {
			transport.setExceptionHandler(error -> {
			});
			transport.connect(message -> Mono.empty()).block();
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE, "init-1",
					AcpTestFixtures.createInitializeRequest()))
				.block();
			assertThat(connectionStreamOpened.await(1, TimeUnit.SECONDS)).isTrue();

			token.set("second");
			transport.sendMessage(AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_SESSION_NEW, "new-1",
					AcpTestFixtures.createNewSessionRequest()))
				.block();
		}
		finally {
			transport.close();
			connectionStreamWriter.close();
		}

		assertThat(sent).extracting(HttpRequest::method).containsExactly("POST", "GET", "POST", "DELETE");
		assertThat(sent).allSatisfy(request -> {
			assertThat(request.headers().allValues("X-Secret-Key")).containsExactly("key");
			assertThat(request.headers().allValues("X-Tenant")).containsExactly("replaced");
		});
		assertThat(sent.get(0).headers().allValues("Authorization")).containsExactly("Bearer first");
		assertThat(sent.get(2).headers().allValues("Authorization")).containsExactly("Bearer second");
		assertThat(sent.get(0).headers().allValues("Accept")).containsExactly("application/json");
	}

	/**
	 * A header the transport sets itself, one the JDK refuses, or one that is not a valid
	 * header fails when it is set, not on the first request.
	 */
	@Test
	void aProtocolRestrictedOrInvalidHeaderFailsWhenItIsSet() {
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, mock(HttpClient.class));

		for (String owned : List.of("Content-Type", "accept", "Acp-Connection-Id", "ACP-SESSION-ID")) {
			assertThatThrownBy(() -> transport.header(owned, "x")).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(owned);
			assertThatThrownBy(() -> transport.header(owned, () -> "x")).isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> transport.header("Host", "evil.example")).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("Host");
		assertThatThrownBy(() -> transport.headers(Map.of("Connection", "close")))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.header("Bad Name", "x")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.header("X-Key", "line\nbreak")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.header("", "x")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.header("X-Key", (String) null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.header("X-Key", (Supplier<String>) null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> transport.headers(null)).isInstanceOf(IllegalArgumentException.class);
	}

	/**
	 * A supplier with no value yet, or one that throws, fails that request's Mono, and a
	 * failed {@code initialize} may be sent again.
	 */
	@Test
	void aHeaderSupplierWithNoValueFailsTheMonoAndInitializeMayBeRetried() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		String body = jsonMapper.writeValueAsString(
				AcpTestFixtures.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
		List<HttpRequest> sent = new CopyOnWriteArrayList<>();
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			sent.add(request);
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			}
			return CompletableFuture.completedFuture(
					response(200, Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), body));
		});
		AtomicReference<String> token = new AtomicReference<>();
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient)
			.header("Authorization", token::get);
		transport.setExceptionHandler(error -> {
		});
		AcpSchema.JSONRPCRequest initialize = AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE,
				"init-1", AcpTestFixtures.createInitializeRequest());
		try {
			assertThatThrownBy(() -> transport.sendMessage(initialize).block())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Authorization");
			assertThat(sent).isEmpty();

			token.set("Bearer token");
			transport.sendMessage(initialize).block();
			assertThat(sent.get(0).headers().allValues("Authorization")).containsExactly("Bearer token");
		}
		finally {
			transport.close();
		}
	}

	/**
	 * A customizer that throws, say because no token is available yet, fails the request's
	 * Mono instead of throwing out of {@code sendMessage}, and a failed {@code initialize} may
	 * be sent again.
	 */
	@Test
	void aRequestCustomizerThatThrowsFailsTheMonoAndInitializeMayBeRetried() throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		String body = jsonMapper.writeValueAsString(
				AcpTestFixtures.createJsonRpcResponse("init-1", AcpTestFixtures.createInitializeResponse()));
		when(httpClient.sendAsync(any(), any())).thenAnswer(invocation -> {
			HttpRequest request = invocation.getArgument(0);
			if ("GET".equals(request.method())) {
				return CompletableFuture.completedFuture(
						response(200, Map.of("Content-Type", "text/event-stream"), emptyBody()));
			}
			return CompletableFuture.completedFuture(
					response(200, Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), body));
		});
		AtomicBoolean signedIn = new AtomicBoolean();
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, httpClient)
			.requestCustomizer(builder -> {
				if (!signedIn.get()) {
					throw new IllegalStateException("not signed in");
				}
				builder.header("Authorization", "Bearer token");
			});
		transport.setExceptionHandler(error -> {
		});
		AcpSchema.JSONRPCRequest initialize = AcpTestFixtures.createJsonRpcRequest(AcpSchema.METHOD_INITIALIZE,
				"init-1", AcpTestFixtures.createInitializeRequest());
		try {
			Mono<Void> first = transport.sendMessage(initialize);
			assertThatThrownBy(first::block).isInstanceOf(IllegalStateException.class).hasMessage("not signed in");

			signedIn.set(true);
			transport.sendMessage(initialize).block();
		}
		finally {
			transport.close();
		}
	}

	@Test
	void requestCustomizerRejectsNull() {
		StreamableHttpAcpClientTransport transport = new StreamableHttpAcpClientTransport(
				URI.create("https://localhost:8443/acp"), jsonMapper, mock(HttpClient.class));

		assertThatThrownBy(() -> transport.requestCustomizer(null)).isInstanceOf(IllegalArgumentException.class);
	}

	private InputStream emptyBody() {
		return new ByteArrayInputStream(new byte[0]);
	}

	private HttpClient initializeHttpClient(AcpSchema.JSONRPCMessage initializeResponse) throws Exception {
		HttpClient httpClient = mock(HttpClient.class);
		String body = jsonMapper.writeValueAsString(initializeResponse);
		HttpResponse<Object> response = response(200,
				Map.of("Content-Type", "application/json", "Acp-Connection-Id", "conn-1"), body);
		when(httpClient.sendAsync(any(), any())).thenReturn(CompletableFuture.completedFuture(response));
		return httpClient;
	}

	private <T> HttpResponse<T> response(int statusCode, Map<String, String> headers, T body) {
		HttpResponse<T> response = mock(HttpResponse.class);
		when(response.statusCode()).thenReturn(statusCode);
		when(response.headers()).thenReturn(HttpHeaders.of(headers.entrySet()
			.stream()
			.collect(Collectors.toMap(Map.Entry::getKey, entry -> List.of(entry.getValue()))),
				(name, value) -> true));
		when(response.body()).thenReturn(body);
		return response;
	}

}
