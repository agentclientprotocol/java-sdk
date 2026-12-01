/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.micronaut.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.StreamableHttpAcpClientTransport;
import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.agentclientprotocol.sdk.micronaut.Eventually.eventually;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The endpoint on Micronaut's own HTTP server, seen from the wire: SSE events reach the client as
 * the agent writes them, also through Micronaut's response compression; a refused WebSocket
 * handshake is an HTTP answer; and the application's close ends open SSE streams and WebSockets
 * instead of waiting for them.
 */
class AcpMicronautServerTest {

	private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}";

	private final HttpClient http = HttpClient.newHttpClient();

	@Test
	void sseEventsArriveAsTheAgentWritesThem() throws Exception {
		try (EmbeddedServer server = server(Map.of(TestAgents.GATED, "true"))) {
			TestAgents.GatedAgent agent = server.getApplicationContext().getBean(TestAgents.GatedAgent.class);
			List<String> chunks = new CopyOnWriteArrayList<>();
			AcpSyncClient client = AcpClient.sync(new StreamableHttpAcpClientTransport(uri(server), AcpJsonMapper.createDefault()))
				.sessionUpdateHandler(notification -> {
					if (notification.update() instanceof AcpSchema.AgentMessageChunk chunk
							&& chunk.content() instanceof AcpSchema.TextContent text) {
						chunks.add(text.text());
					}
				})
				.build();
			try {
				client.initialize();
				String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/tmp", List.of())).sessionId();
				CompletableFuture<AcpSchema.PromptResponse> prompt = CompletableFuture.supplyAsync(() -> client
					.prompt(new AcpSchema.PromptRequest(sessionId, List.of(new AcpSchema.TextContent("go")))));

				// The first event is on the client while the prompt still runs.
				eventually(Duration.ofSeconds(10), () -> assertThat(chunks).containsExactly("before the gate"));
				assertThat(prompt).isNotDone();

				agent.gate.countDown();
				assertThat(prompt.get(10, TimeUnit.SECONDS).stopReason()).isEqualTo(AcpSchema.StopReason.END_TURN);
				eventually(Duration.ofSeconds(5),
						() -> assertThat(chunks).containsExactly("before the gate", "after the gate"));
			}
			finally {
				agent.gate.countDown();
				client.closeGracefully();
			}
		}
	}

	/**
	 * Micronaut compresses a text response of unknown length when the client accepts gzip; the
	 * stream's frames still arrive one by one, each flushed through the compressor.
	 */
	@Test
	void aCompressedStreamStillDeliversEachFrame() throws Exception {
		try (EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true"))) {
			String connection = initialize(server);
			HttpResponse<InputStream> stream = http.send(HttpRequest.newBuilder(uri(server))
				.header("Accept", "text/event-stream")
				.header("Accept-Encoding", "gzip")
				.header("Acp-Connection-Id", connection)
				.build(), HttpResponse.BodyHandlers.ofInputStream());
			assertThat(stream.statusCode()).isEqualTo(200);
			assertThat(stream.headers().firstValue("Content-Type")).hasValue("text/event-stream");
			assertThat(stream.headers().firstValue("Content-Encoding")).hasValue("gzip");
			try (InputStream body = stream.body()) {
				// The opening comment, decompressed, while the stream stays open. Read by hand: a
				// Reader over GZIPInputStream waits for more bytes than one frame.
				CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> firstFrame(body));
				assertThat(first.get(5, TimeUnit.SECONDS)).startsWith(":").endsWith("\n\n");
			}
		}
	}

	/**
	 * Stopping the server (as Micronaut's SIGTERM hook does) or closing the context, with
	 * Micronaut's graceful shutdown on or off, ends an open SSE stream with the endpoint's closing
	 * comment and an open WebSocket, and returns well within the endpoint's shutdown timeout. A
	 * WebSocket client sees the connection drop (1006), not 1001: Micronaut closes its WebSocket
	 * sessions itself when the server stops, before any shutdown hook of the application runs.
	 */
	@ParameterizedTest
	@CsvSource({ "false,false", "true,false", "false,true", "true,true" })
	void closingTheApplicationEndsOpenStreamsAndWebSockets(boolean gracefulShutdown, boolean contextClose)
			throws Exception {
		EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true", "acp.agent.transport.http.shutdown-timeout",
				"2s", "micronaut.lifecycle.graceful-shutdown.enabled", String.valueOf(gracefulShutdown)));
		String connection = initialize(server);
		HttpResponse<InputStream> stream = http.send(HttpRequest.newBuilder(uri(server))
			.header("Accept", "text/event-stream")
			.header("Acp-Connection-Id", connection)
			.build(), HttpResponse.BodyHandlers.ofInputStream());
		List<String> frames = new CopyOnWriteArrayList<>();
		CompletableFuture<Void> streamEnded = CompletableFuture.runAsync(() -> readAll(stream.body(), frames));
		eventually(Duration.ofSeconds(5), () -> assertThat(frames).isNotEmpty());

		CloseRecorder socketEvents = new CloseRecorder();
		WebSocket socket = http.newWebSocketBuilder()
			.buildAsync(URI.create("ws://localhost:" + server.getPort() + "/acp"), socketEvents)
			.get(5, TimeUnit.SECONDS);
		socket.sendText(INITIALIZE, true).get(5, TimeUnit.SECONDS);
		eventually(Duration.ofSeconds(5), () -> assertThat(socketEvents.texts).isNotEmpty());

		long start = System.nanoTime();
		if (contextClose) {
			server.getApplicationContext().close();
		}
		else {
			server.close();
		}
		Duration took = Duration.ofNanos(System.nanoTime() - start);

		// Bounded by the endpoint's shutdown timeout (2s) plus the runtime's margin, never hanging
		// on the open stream or socket.
		assertThat(took).isLessThan(Duration.ofSeconds(7));
		streamEnded.get(5, TimeUnit.SECONDS);
		// The opening comment, then the closing one.
		assertThat(frames).hasSizeGreaterThanOrEqualTo(2).last().asString().startsWith(":");
		assertThat(frames).last().asString().isNotEqualTo(frames.get(0));
		assertThat(socketEvents.closed.get(5, TimeUnit.SECONDS)).isIn(1001, 1006);
	}

	/**
	 * With Micronaut's graceful shutdown off, the SSE stream still ends with the closing comment
	 * when the context shuts Netty's event loops down before it destroys the agent runtime, which
	 * closes every connection: the runtime drains the endpoint as the context's stop begins
	 * ({@code ShutdownEvent}), before any bean is destroyed, and waits until each stream's end has
	 * been written to its connection.
	 */
	@ParameterizedTest
	@CsvSource({ "false", "true" })
	void theClosingCommentIsWrittenBeforeTheEventLoopsStop(boolean contextClose) throws Exception {
		EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true", TestAgents.EVENT_LOOPS_FIRST, "true",
				"acp.agent.transport.http.shutdown-timeout", "2s"));
		String connection = initialize(server);
		HttpResponse<InputStream> stream = http.send(HttpRequest.newBuilder(uri(server))
			.header("Accept", "text/event-stream")
			.header("Acp-Connection-Id", connection)
			.build(), HttpResponse.BodyHandlers.ofInputStream());
		List<String> frames = new CopyOnWriteArrayList<>();
		CompletableFuture<Void> streamEnded = CompletableFuture.runAsync(() -> readAll(stream.body(), frames));
		TestAgents.EventLoopsFirst.STREAM_ENDED = streamEnded;
		eventually(Duration.ofSeconds(5), () -> assertThat(frames).isNotEmpty());

		if (contextClose) {
			server.getApplicationContext().close();
		}
		else {
			server.close();
		}

		streamEnded.get(5, TimeUnit.SECONDS);
		assertThat(frames).hasSizeGreaterThanOrEqualTo(2).last().asString().startsWith(":");
		assertThat(frames).last().asString().isNotEqualTo(frames.get(0));
	}

	@Test
	void aWebSocketFromAForeignOriginIsRefusedWith403() throws Exception {
		try (EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true"))) {
			CompletableFuture<WebSocket> socket = http.newWebSocketBuilder()
				.header("Origin", "https://evil.example")
				.buildAsync(URI.create("ws://localhost:" + server.getPort() + "/acp"), new CloseRecorder());
			assertThatThrownBy(() -> socket.get(5, TimeUnit.SECONDS)).cause()
				.isInstanceOfSatisfying(WebSocketHandshakeException.class,
						refused -> assertThat(refused.getResponse().statusCode()).isEqualTo(403));
		}
	}

	@Test
	void thePathIsConfigurableAndATrailingSlashIsTheSamePath() throws Exception {
		try (EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true", "acp.agent.transport.http.path", "agents/acp/"))) {
			URI base = URI.create("http://localhost:" + server.getPort() + "/agents/acp");
			HttpResponse<String> answer = http.send(post(base, INITIALIZE), HttpResponse.BodyHandlers.ofString());
			assertThat(answer.statusCode()).isEqualTo(200);
			HttpResponse<String> noConnection = http.send(
					HttpRequest.newBuilder(URI.create(base + "/")).header("Accept", "text/event-stream").build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(noConnection.statusCode()).isEqualTo(400);
			assertThat(noConnection.body()).contains("Acp-Connection-Id");
		}
	}

	/** The endpoint answers every method, as on every host: PUT is refused by it, not by Micronaut. */
	@Test
	void theEndpointAnswersWrongMethodsAndMediaTypes() throws Exception {
		try (EmbeddedServer server = server(Map.of(TestAgents.ECHO, "true"))) {
			HttpResponse<String> put = http.send(
					HttpRequest.newBuilder(uri(server)).PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(put.statusCode()).isEqualTo(405);
			assertThat(put.headers().firstValue("Allow")).hasValue("GET, POST, DELETE");
			HttpResponse<String> text = http.send(HttpRequest.newBuilder(uri(server))
				.header("Content-Type", "text/plain")
				.POST(HttpRequest.BodyPublishers.ofString("hi"))
				.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(text.statusCode()).isEqualTo(415);
			HttpResponse<String> noStream = http.send(
					HttpRequest.newBuilder(uri(server)).header("Accept", "application/json").build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(noStream.statusCode()).isEqualTo(406);
		}
	}

	/**
	 * A body past the endpoint's limit is answered 413 also when it arrives chunked, without a
	 * {@code Content-Length} to refuse it by: the host stops reading past the limit.
	 */
	@Test
	void aChunkedBodyPastTheLimitIs413() throws Exception {
		try (EmbeddedServer server = server(
				Map.of(TestAgents.ECHO, "true", "acp.agent.transport.http.max-post-body-size", "64"))) {
			byte[] large = ("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"pad\":\""
					+ "x".repeat(4096) + "\"}}").getBytes(StandardCharsets.UTF_8);
			HttpResponse<String> answer = http.send(HttpRequest.newBuilder(uri(server))
				.header("Content-Type", "application/json")
				.header("Accept", "application/json, text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(large)))
				.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(answer.statusCode()).isEqualTo(413);
			HttpResponse<Void> head = http.send(
					HttpRequest.newBuilder(uri(server)).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
					HttpResponse.BodyHandlers.discarding());
			assertThat(head.statusCode()).isEqualTo(405);
		}
	}

	/** Configured for HTTP without an {@code @AcpAgent} bean, the path answers 404. */
	@Test
	void withoutAnAgentThePathIsNotFound() throws Exception {
		try (EmbeddedServer server = server(Map.of())) {
			assertThat(http.send(post(uri(server), INITIALIZE), HttpResponse.BodyHandlers.ofString()).statusCode())
				.isEqualTo(404);
			assertThat(http.send(HttpRequest.newBuilder(uri(server)).build(), HttpResponse.BodyHandlers.ofString())
				.statusCode()).isEqualTo(404);
		}
	}

	private static EmbeddedServer server(Map<String, Object> properties) {
		Map<String, Object> all = new java.util.HashMap<>(properties);
		all.put("acp.agent.transport.type", "http");
		all.put("micronaut.server.port", "-1");
		return ApplicationContext.run(EmbeddedServer.class, all);
	}

	private static URI uri(EmbeddedServer server) {
		return URI.create("http://localhost:" + server.getPort() + "/acp");
	}

	private static HttpRequest post(URI uri, String json) {
		return HttpRequest.newBuilder(uri)
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString(json))
			.build();
	}

	private String initialize(EmbeddedServer server) throws IOException, InterruptedException {
		HttpResponse<String> answer = http.send(post(uri(server), INITIALIZE), HttpResponse.BodyHandlers.ofString());
		assertThat(answer.statusCode()).isEqualTo(200);
		return answer.headers().firstValue("Acp-Connection-Id").orElseThrow();
	}

	/** Reads a gzip-compressed SSE stream up to the end of its first frame. */
	private static String firstFrame(InputStream compressed) {
		try {
			GZIPInputStream body = new GZIPInputStream(compressed);
			StringBuilder frame = new StringBuilder();
			byte[] buffer = new byte[256];
			while (frame.indexOf("\n\n") < 0) {
				int read = body.read(buffer);
				if (read < 0) {
					break;
				}
				frame.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
			}
			return frame.toString();
		}
		catch (IOException ex) {
			throw new CompletionException(ex);
		}
	}

	/** Reads SSE lines until the server ends the stream. */
	private static void readAll(InputStream body, List<String> frames) {
		try (BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
			for (String line = lines.readLine(); line != null; line = lines.readLine()) {
				if (!line.isEmpty()) {
					frames.add(line);
				}
			}
		}
		catch (IOException ex) {
			throw new CompletionException(ex);
		}
	}

	/** Records the texts a WebSocket receives, and its close code. */
	private static final class CloseRecorder implements WebSocket.Listener {

		final List<String> texts = new CopyOnWriteArrayList<>();

		final CompletableFuture<Integer> closed = new CompletableFuture<>();

		@Override
		public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
			texts.add(data.toString());
			webSocket.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
			closed.complete(statusCode);
			return null;
		}

		@Override
		public void onError(WebSocket webSocket, Throwable error) {
			closed.complete(1006);
		}

	}

}
