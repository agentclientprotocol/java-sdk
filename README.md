# ACP Java SDK

[![CI](https://img.shields.io/github/actions/workflow/status/agentclientprotocol/java-sdk/ci.yml?branch=main&label=CI)](https://github.com/agentclientprotocol/java-sdk/actions/workflows/ci.yml)
[![Cross-SDK nightly](https://img.shields.io/github/actions/workflow/status/agentclientprotocol/java-sdk/cross-sdk.yml?branch=main&label=cross-SDK%20nightly)](https://github.com/agentclientprotocol/java-sdk/actions/workflows/cross-sdk.yml)
[![Dependency scan](https://img.shields.io/github/actions/workflow/status/agentclientprotocol/java-sdk/dependency-scan.yml?branch=main&label=dependency%20scan)](https://github.com/agentclientprotocol/java-sdk/actions/workflows/dependency-scan.yml)
[![Java interop](https://img.shields.io/github/actions/workflow/status/agentclientprotocol/java-sdk/interop-java.yml?branch=main&label=Java%20interop)](https://github.com/agentclientprotocol/java-sdk/actions/workflows/interop-java.yml)
[![Maven Central](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Frepo1.maven.org%2Fmaven2%2Fcom%2Fagentclientprotocol%2Facp-core%2Fmaven-metadata.xml&label=Maven%20Central)](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![Java 17+](https://img.shields.io/badge/Java-17%2B-blue)](pom.xml)

> **Documentation**: https://lab.pollack.ai/docs/acp-java-sdk | [API Reference](https://lab.pollack.ai/docs/acp-java-sdk/reference/java) | [Tutorial](https://lab.pollack.ai/docs/acp-java-sdk/tutorial)

Pure Java implementation of the [Agent Client Protocol (ACP)](https://agentclientprotocol.com/) specification for building both clients and agents.

## Overview

The Agent Client Protocol (ACP) standardizes communication between code editors and coding agents. This SDK provides two modules:

- **Client** — connect to and interact with ACP-compliant agents
- **Agent** — build ACP-compliant agents in Java

Three API styles for building agents:

| Style | Best for | Example |
|-------|----------|---------|
| [**Annotation-based**](#2-hello-world-agent-annotation-based) | Least boilerplate — `@AcpAgent`, `@Prompt` annotations | [Jump to example](#2-hello-world-agent-annotation-based) |
| [**Sync**](#3-hello-world-agent-sync) | Simple blocking handlers with plain return values | [Jump to example](#3-hello-world-agent-sync) |
| [**Async**](#4-hello-world-agent-async) | Reactive applications using Project Reactor `Mono` | [Jump to example](#4-hello-world-agent-async) |

**Key Features:**
- Java 17+, type-safe, stdio, WebSocket and Streamable HTTP transports
- Capability negotiation and structured error handling
- For a hands-on walkthrough, see the **[ACP Java Tutorial](https://github.com/markpollack/acp-java-tutorial)**

## Quality

Every gate below runs in `./mvnw verify` (or in the workflow named) and fails the build; violations
are fixed, never baselined. Each badge links to the file that enforces it.

| Gate | What it guarantees |
|------|--------------------|
| [![NullAway](https://img.shields.io/badge/NullAway-JSpecify%20%C2%B7%20%40NullMarked-brightgreen)](pom.xml) | Every SDK package is `@NullMarked`; a possible null dereference is a compile error (JDK 21+ build, `errorprone` profile). |
| [![Error Prone](https://img.shields.io/badge/Error%20Prone-warnings%20fail-brightgreen)](pom.xml) | Error Prone's default checks, plus unused Reactor results and stray `System.out`, fail compilation. |
| [![ArchUnit](https://img.shields.io/badge/ArchUnit-every%20module%20%C2%B7%20no%20cycles-brightgreen)](acp-core/src/test/java/com/agentclientprotocol/sdk/ArchitectureTest.java) | Each module's layering is tested; no package cycles, and transports never reach session internals. |
| [![PMD](https://img.shields.io/badge/PMD-complexity%20%2B%20duplication%20%C2%B7%20no%20baseline-brightgreen)](config/pmd/ruleset.xml) | Methods stay below cognitive and cyclomatic complexity limits; copy-paste over 100 tokens fails. |
| [![SpotBugs](https://img.shields.io/badge/SpotBugs-rank%20%E2%89%A4%209%20%2B%20concurrency-brightgreen)](config/spotbugs/spotbugs-include.xml) | Every bug at rank 9 or worse, and the multithreading bug patterns at any rank, fail the build. |
| [![JaCoCo](https://img.shields.io/badge/JaCoCo-acp--core%2090%25%20line%20%C2%B7%2078%25%20branch-brightgreen)](acp-core/pom.xml) | Each module has line and branch coverage floors in its `pom.xml`; coverage cannot silently drop. |
| [![Lincheck](https://img.shields.io/badge/Lincheck-model--checked%20concurrency-brightgreen)](acp-core/src/test/java/com/agentclientprotocol/sdk/spec/ActivePromptsLincheckTest.java) | The concurrent core (prompt turns, pending responses, inbound requests, SSE streams) is model-checked for linearizability. |
| [![PIT](https://img.shields.io/badge/PIT-protocol%20core%20%E2%89%A5%2085%25-brightgreen)](acp-core/pom.xml) | Mutation testing proves the protocol core's tests catch at least 85% of injected bugs (`-Ppit`, `pit.yml`). |
| [![OSV scan](https://img.shields.io/badge/OSV-dependency%20scan-brightgreen)](.github/workflows/dependency-scan.yml) | Resolved dependencies are scanned weekly and on every pom change; CVSS 7 or higher (or unscored) fails. |
| [![Cross-SDK interop](https://img.shields.io/badge/interop-TypeScript%20%C2%B7%20Rust%20%C2%B7%20Python%20%C2%B7%20Kotlin%20%C3%97%20stdio%20%C2%B7%20HTTP%20%C2%B7%20WebSocket-brightgreen)](integration-testing/README.md) | The Java client and agent talk to the other ACP SDKs over every transport each supports (Kotlin: stdio and WebSocket). |

The interop and conformance suite is described in [`integration-testing/README.md`](integration-testing/README.md).

## Installation

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-core</artifactId>
    <version>0.85.0</version>
</dependency>
```

From 0.18.0, `acp-core` contains no JSON implementation. If you depend on `acp-core` alone, add one
JSON module next to it; `acp-agent-support`, `acp-test` and
`acp-streamable-http-jetty` already bring `acp-json-jackson2`, so users of those need nothing more:
```xml
<!-- Jackson 2 (com.fasterxml.jackson.databind) -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-json-jackson2</artifactId>
    <version>0.85.0</version>
</dependency>
<!-- or Jackson 3 (tools.jackson.databind), for example alongside Spring Boot 4 -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-json-jackson3</artifactId>
    <version>0.85.0</version>
</dependency>
```

Both write the same bytes on the wire. `AcpJsonMapper.createDefault()` chooses by
`AcpJsonMapperSupplier.priority()`: with both modules on the classpath Jackson 3 (-100) wins over
Jackson 2 (-200), and an application's own supplier (default 0) wins over both. To force one, set
the system property `acp.json.mapper.supplier` to the supplier's class name, for example
`com.agentclientprotocol.sdk.json.JacksonAcpJsonMapperSupplier`.

**Supported Jackson versions.** `acp-json-jackson2` needs Jackson **2.18.1 or later** and
`acp-json-jackson3` needs Jackson **3.0.0 or later**, for jackson-core and jackson-databind alike;
the SDK is built and released against the versions in its POM (Jackson 2.22.3 and 3.1.7).
Frameworks manage their own Jackson version: Quarkus 3.40 (Jackson 2.21.7) and Spring Boot 4.1
(Jackson 3.1.7) are within these floors. Creating a mapper checks the versions on the classpath and
fails at once with an `IllegalStateException` that names the version found and the one required,
instead of a `NoSuchMethodError` on the first message. Keep the Jackson artifacts on one version,
for example by importing `com.fasterxml.jackson:jackson-bom` (or `tools.jackson:jackson-bom`).

For annotation-based agent development:
```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-agent-support</artifactId>
    <version>0.85.0</version>
</dependency>
```

For Streamable HTTP server support (agents accepting remote HTTP/SSE connections):
```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-streamable-http-jetty</artifactId>
    <version>0.85.0</version>
</dependency>
```

To serve an `@AcpAgent` from a framework, or inject an ACP client, use its integration instead
(each README has the full setup, with every property):
```xml
<!-- Spring Boot 4.1 -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-spring-boot-starter</artifactId>
    <version>0.85.0</version>
</dependency>
<!-- Quarkus 3.40 -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-quarkus</artifactId>
    <version>0.85.0</version>
</dependency>
<!-- Micronaut 4, with acp-micronaut-processor on the annotation processor path -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-micronaut</artifactId>
    <version>0.85.0</version>
</dependency>
```
Guides: [Spring Boot](acp-spring-boot-autoconfigure/README.md), [Quarkus](acp-quarkus/README.md),
[Micronaut](acp-micronaut/README.md). The module READMEs write the version as `${acp.version}`; every
module is released together, so use the same version for all of them.

For snapshot builds (unreleased features), add the snapshot repository and use `0.86.0-SNAPSHOT`:
```xml
<repositories>
    <repository>
        <id>central-snapshots</id>
        <url>https://central.sonatype.com/repository/maven-snapshots/</url>
        <snapshots><enabled>true</enabled></snapshots>
        <releases><enabled>false</enabled></releases>
    </repository>
</repositories>
```

---

## Getting Started

### 1. Hello World Client

Connect to an ACP agent and send a prompt ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-01-first-contact)):

```java
import com.agentclientprotocol.sdk.client.*;
import com.agentclientprotocol.sdk.client.transport.*;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import java.util.List;

// Launch Gemini CLI as an ACP agent subprocess
var params = AgentParameters.builder("gemini").arg("--experimental-acp").build();
var transport = new StdioAcpClientTransport(params);

// Create client — sessionUpdateHandler prints the agent's streamed response
AcpSyncClient client = AcpClient.sync(transport)
    .sessionUpdateHandler(notification -> {
        if (notification.update() instanceof AgentMessageChunk msg) {
            System.out.print(((TextContent) msg.content()).text());
        }
    })
    .build();

// Three-phase lifecycle: initialize → session → prompt
client.initialize();
var session = client.newSession(new NewSessionRequest("/workspace", List.of()));
var response = client.prompt(new PromptRequest(
    session.sessionId(),
    List.of(new TextContent("What is 2+2? Reply with just the number."))
));
// Output: 4
// Stop reason: END_TURN

System.out.println("\nStop reason: " + response.stopReason());
client.close();
```

### 2. Hello World Agent (Annotation-Based)

The simplest way to build an agent — use annotations ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-12-echo-agent)):

```java
import com.agentclientprotocol.sdk.annotation.*;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.support.AcpAgentSupport;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;

@AcpAgent(name = "hello-agent", version = "1.0")
class HelloAgent {

    @NewSession
    NewSessionResponse newSession() {
        return new NewSessionResponse(UUID.randomUUID().toString(), null, null);
    }

    @Prompt
    PromptResponse prompt(PromptRequest req, SyncPromptContext ctx) {
        ctx.sendMessage("Hello from the agent!");
        return PromptResponse.endTurn();
    }
}

// Bootstrap and run
AcpAgentSupport.create(new HelloAgent())
    .transport(new StdioAcpAgentTransport())
    .run();
```

The agent answers `initialize` with what its annotations declare: a capability for each handler
(`@LoadSession` advertises `loadSession`, and so on), `agentInfo` from `@AcpAgent`, and declared
auth methods, prompt content and MCP transports. No `@Initialize` method is needed.

### 3. Hello World Agent (Sync)

The builder API with blocking handlers and plain return values:

```java
import com.agentclientprotocol.sdk.agent.*;
import com.agentclientprotocol.sdk.agent.transport.*;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import java.util.UUID;

var transport = new StdioAcpAgentTransport();

// Sync agent — plain return values, no Mono
AcpSyncAgent agent = AcpAgent.sync(transport)
    .initializeHandler(req -> InitializeResponse.ok())
    .newSessionHandler(req ->
        new NewSessionResponse(UUID.randomUUID().toString(), null, null))
    .promptHandler((req, context) -> {
        context.sendMessage("Hello from the agent!");  // blocking void method
        return PromptResponse.endTurn();
    })
    .build();

agent.run();  // Blocks until client disconnects
```

### 4. Hello World Agent (Async)

For reactive applications, use the async API with Project Reactor ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-22-async-agent)):

```java
import com.agentclientprotocol.sdk.agent.*;
import com.agentclientprotocol.sdk.agent.transport.*;
import com.agentclientprotocol.sdk.spec.AcpSchema.*;
import reactor.core.publisher.Mono;
import java.util.UUID;

var transport = new StdioAcpAgentTransport();

// Async agent — handlers return Mono
AcpAsyncAgent agent = AcpAgent.async(transport)
    .initializeHandler(req -> Mono.just(InitializeResponse.ok()))
    .newSessionHandler(req -> Mono.just(
        new NewSessionResponse(UUID.randomUUID().toString(), null, null)))
    .promptHandler((req, context) ->
        context.sendMessage("Hello from the agent!")
            .then(Mono.just(PromptResponse.endTurn())))
    .build();

agent.start().then(agent.awaitTermination()).block();
```

`awaitTermination()` completes once the client has closed the agent's standard input and every
request received before has been answered (at most `StdioAcpAgentTransport.DEFAULT_DRAIN_TIMEOUT`
later; a request still unanswered then is answered with `-32800`), so a client that writes its
requests and closes the pipe still reads every answer.

---

## Progressive Examples

### 5. Streaming Updates

Send real-time updates to the client during prompt processing (tutorial: [client-side](https://github.com/markpollack/acp-java-tutorial/tree/main/module-05-streaming-updates), [agent-side](https://github.com/markpollack/acp-java-tutorial/tree/main/module-14-sending-updates)).

**Annotation-based:**
```java
@Prompt
PromptResponse prompt(PromptRequest req, SyncPromptContext ctx) {
    ctx.sendThought("Thinking...");
    ctx.sendMessage("Here's my response.");
    return PromptResponse.endTurn();
}
```

**Sync:**
```java
.promptHandler((req, context) -> {
    context.sendThought("Thinking...");
    context.sendMessage("Here's my response.");
    return PromptResponse.endTurn();
})
```

**Async:**
```java
.promptHandler((req, context) ->
    context.sendThought("Thinking...")
        .then(context.sendMessage("Here's my response."))
        .then(Mono.just(PromptResponse.endTurn())))
```

**Client - receiving updates:**
```java
AcpSyncClient client = AcpClient.sync(transport)
    .sessionUpdateHandler(notification -> {
        var update = notification.update();
        if (update instanceof AgentMessageChunk msg) {
            System.out.print(((TextContent) msg.content()).text());
        }
    })
    .build();
```

### 6. Agent-to-Client Requests

Agents can request file operations from the client ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-15-agent-requests)). The `context` parameter provides access to all agent capabilities.

**Agent (Sync) - reading files:**
```java
AcpSyncAgent agent = AcpAgent.sync(transport)
    .promptHandler((req, context) -> {
        // Convenience methods on SyncPromptContext
        String content = context.readFile("pom.xml");
        context.writeFile("output.txt", "Hello!");
        // The raw ACP requests are on context.client()
        String firstLines = context.client()
            .readTextFile(new ReadTextFileRequest(context.getSessionId(), "pom.xml", 1, 10))
            .content();
        return PromptResponse.endTurn();
    })
    .build();

agent.run();
```

**Client - registering file handlers:**
```java
AcpSyncClient client = AcpClient.sync(transport)
    .readTextFileHandler((ReadTextFileRequest req) -> {
        // Handlers receive typed requests directly
        String content = Files.readString(Path.of(req.path()));
        return new ReadTextFileResponse(content);
    })
    .writeTextFileHandler((WriteTextFileRequest req) -> {
        Files.writeString(Path.of(req.path()), req.content());
        return new WriteTextFileResponse();
    })
    .build();
```

### 7. Capability Negotiation

Check what features the peer supports before using them ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-17-capability-negotiation)):

A client builder without `clientCapabilities(..)` advertises what its handlers serve:
`fs.readTextFile` and `fs.writeTextFile` for their handlers, `terminal` once all five terminal
handlers are registered, and form-mode elicitation for an elicitation handler. Set
`clientCapabilities(..)` for what handlers cannot say (URL-mode elicitation, boolean config
options, `_meta`); explicit capabilities replace the derived ones, and `build()` fails if one is
advertised without its handler:
`ClientCapabilities.builder().readTextFile().writeTextFile().session(ClientSessionCapabilities.withBooleanConfigOptions()).build()`.

```java
// Client: the handlers advertise the file capabilities, check the agent's after initialize
AcpSyncClient client = AcpClient.sync(transport)
    .readTextFileHandler(req -> new ReadTextFileResponse(read(req.path())))
    .writeTextFileHandler(req -> write(req.path(), req.content()))
    .build();
client.initialize();

NegotiatedCapabilities agentCaps = client.getAgentCapabilities();
if (agentCaps.supportsLoadSession()) {
    // Agent supports session persistence
}
if (agentCaps.supportsImageContent()) {
    // Agent can handle image content in prompts
}
```

```java
// Agent: check client capabilities before requesting operations
NegotiatedCapabilities clientCaps = agent.getClientCapabilities();
if (clientCaps.supportsReadTextFile()) {
    agent.readTextFile(...);
} else {
    // Client doesn't support file reading - handle gracefully
}

// Or use require methods (throws AcpCapabilityException if not supported)
clientCaps.requireWriteTextFile();
agent.writeTextFile(...);
```

### 8. Error Handling

A request that fails with a JSON-RPC error code throws `AcpError`; a handler answers with an error by
throwing `AcpProtocolException`. Handle protocol errors with structured exceptions ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-11-error-handling)):

```java
import com.agentclientprotocol.sdk.error.*;
import com.agentclientprotocol.sdk.spec.AcpError;

try {
    client.prompt(request);
} catch (AcpError e) {
    // The agent answered with an error, or with a response the SDK rejected (see getData())
    if (e.getCode() == AcpErrorCodes.AUTHENTICATION_REQUIRED) {
        // The agent wants authenticate() first
    } else if (e.getCode() == AcpErrorCodes.METHOD_NOT_FOUND) {
        // Agent doesn't support this method
    }
    System.err.println("Error " + e.getCode() + ": " + e.getMessage());
} catch (AcpCapabilityException e) {
    // Tried to use a capability the peer doesn't support
    System.err.println("Capability not supported: " + e.getCapability());
} catch (AcpConnectionException e) {
    // Transport-level connection error
}
```

### 9. WebSocket Transport

Use WebSocket instead of stdio for network-based communication:

**Client (JDK-native, no extra dependencies):**
```java
import com.agentclientprotocol.sdk.client.transport.WebSocketAcpClientTransport;
import java.net.URI;

var transport = new WebSocketAcpClientTransport(
    URI.create("ws://localhost:8080/acp"),
    AcpJsonMapper.createDefault()
);
AcpSyncClient client = AcpClient.sync(transport).build();
```

**Agent (requires acp-streamable-http-jetty module):** `StreamableHttpAcpAgentTransport` serves the
WebSocket upgrade and the Streamable HTTP profile on the same path, one agent per connection.
```java
import com.agentclientprotocol.sdk.agent.AcpAgentFactory;
import com.agentclientprotocol.sdk.agent.transport.StreamableHttpAcpAgentTransport;

AcpAgentFactory agents = AcpAgentFactory.async(transport -> AcpAgent.async(transport)
    // ... handlers ...
    .build());

var server = new StreamableHttpAcpAgentTransport(8080, AcpJsonMapper.createDefault(), agents);
server.start().block();  // ws://localhost:8080/acp and http://localhost:8080/acp
```

The listener binds the loopback interface (`127.0.0.1` and `::1`) by default and has no
authentication of its own, so only programs on the same machine can reach it. Exposing it is an
explicit opt-in, `StreamableHttpAcpAgentTransportOptions.builder().host("0.0.0.0")`; put a proxy
that authenticates in front. Browser requests whose `Origin` is not a loopback one are refused with
403 unless listed with `allowedOrigins(...)`.

---

## API Reference

### Packages

| Package | Description |
|---------|-------------|
| `com.agentclientprotocol.sdk.spec` | Protocol types (`AcpSchema.*`), the JSON-RPC sessions and the transport contracts (`AcpClientTransport`, `AcpAgentTransport`) |
| `com.agentclientprotocol.sdk.client` | Client SDK (`AcpClient`, `AcpAsyncClient`, `AcpSyncClient`) |
| `com.agentclientprotocol.sdk.client.queue` | The turn queue from acp-turn-queue (`AcpTurnQueue`, `QueuedTurn`, `TurnListener`): prompts to a busy session wait their turn instead of being refused |
| `com.agentclientprotocol.sdk.client.transport` | Client transports (`StdioAcpClientTransport`, `WebSocketAcpClientTransport`, `StreamableHttpAcpClientTransport`) |
| `com.agentclientprotocol.sdk.agent` | Agent SDK (`AcpAgent`, `AcpAsyncAgent`, `AcpSyncAgent`, `AcpAgentFactory`) |
| `com.agentclientprotocol.sdk.agent.transport` | Agent transports (`StdioAcpAgentTransport`; the in-process `InMemoryTransportPair`, which also hands out its client side; `StreamableHttpAcpServlet` from acp-http-servlet; `StreamableHttpAcpAgentTransport` from acp-streamable-http-jetty; `StreamableHttpAcpAgentTransportOptions` from acp-http-core) |
| `com.agentclientprotocol.sdk.http.webflux` | The Spring WebFlux host from acp-http-webflux (`AcpWebFluxHost`) |
| `com.agentclientprotocol.sdk.http.server` | The host contract from acp-http-core (`AcpHttpEndpoint`, `AcpHttpExchange`, `AcpHttpReply`, `AcpWsHandshake`), for writing a server adapter; unstable |
| `com.agentclientprotocol.sdk.agent.support` | Annotation-based agent runtime (`AcpAgentSupport`), with its `resolver`, `handler`, `interceptor` and `invocation` extension points |
| `com.agentclientprotocol.sdk.annotation` | Agent annotations (`@AcpAgent`, `@Prompt`, etc.) |
| `com.agentclientprotocol.sdk.capabilities` | Capability negotiation (`NegotiatedCapabilities`) |
| `com.agentclientprotocol.sdk.error` | Exceptions (`AcpProtocolException`, `AcpCapabilityException`) |
| `com.agentclientprotocol.sdk.json` | JSON mapping abstraction (`AcpJsonMapper`, `TypeRef`); the Jackson 2 implementation (`JacksonAcpJsonMapper`) from acp-json-jackson2 |
| `com.agentclientprotocol.sdk.json.jackson3` | Jackson 3 implementation (`Jackson3AcpJsonMapper`) from acp-json-jackson3 |
| `com.agentclientprotocol.sdk.test` | Test support from acp-test (`MockAcpAgent`, `MockAcpClient`) |

### Maven Artifacts

| Artifact | Description |
|----------|-------------|
| [`acp-core`](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core) | Client and Agent SDKs, stdio, WebSocket, and Streamable HTTP client transports; needs one JSON module |
| `acp-json-jackson2` | JSON implementation on Jackson 2 (`JacksonAcpJsonMapper`); brought in by the transport and agent-support modules |
| `acp-json-jackson3` | JSON implementation on Jackson 3 (`Jackson3AcpJsonMapper`) |
| `acp-http-core` | The framework-neutral ACP endpoint behind every HTTP host: routing, sessions, SSE mailboxes, the status and close-code table, the `Origin` check and shutdown, and the host contract (`com.agentclientprotocol.sdk.http.server`) |
| `acp-http-servlet` | The endpoint as a Servlet 6 servlet, `StreamableHttpAcpServlet`, with WebSocket upgrades on the same path through Jakarta WebSocket 2.1: Spring MVC, Tomcat, Jetty, Undertow |
| `acp-http-webflux` | The endpoint as a Spring WebFlux `RouterFunction`, `AcpWebFluxHost`: Streamable HTTP and WebSocket on one path of a WebFlux application's own server (Reactor Netty, Tomcat, Jetty) |
| `acp-streamable-http-jetty` | The SDK's own listener, `StreamableHttpAcpAgentTransport`: embedded Jetty 12.1 running the servlet, for agents served from a plain Java program |
| [`acp-annotations`](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-annotations) | `@AcpAgent`, `@Prompt`, and other annotations |
| [`acp-agent-support`](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-agent-support) | Annotation-based agent runtime |
| `acp-turn-queue` | Queues prompt turns per session over one client, so several people can prompt one session, each turn with its own caller; not part of the ACP specification ([README](acp-turn-queue/README.md)) |
| [`acp-test`](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-test) | In-memory transport and mock utilities for testing |
| `acp-spring-boot-starter` | Spring Boot 4.1 starter: serves an `@AcpAgent` bean over stdio, Streamable HTTP or WebSocket, and builds a client from `spring.acp.client.*`; the autoconfiguration is `acp-spring-boot-autoconfigure` ([README](acp-spring-boot-autoconfigure/README.md)) |
| `acp-micronaut` | Micronaut 4 integration: serves an `@AcpAgent` bean over stdio, or Streamable HTTP and WebSocket on Micronaut's own HTTP server, and builds a client from `acp.client.*` ([README](acp-micronaut/README.md)) |
| `acp-micronaut-processor` | Micronaut annotation processing: makes an `@AcpAgent` class a singleton bean; add it to the annotation processor path ([README](acp-micronaut/README.md)) |
| `acp-quarkus` | Quarkus extension: an `@AcpAgent` bean over stdio, or Streamable HTTP and WebSocket on the Quarkus HTTP server; client beans from `quarkus.acp.*` ([README](acp-quarkus/README.md)) |

### Transports

| Transport | Client | Agent | Module |
|-----------|--------|-------|--------|
| Stdio | `StdioAcpClientTransport` | `StdioAcpAgentTransport` | acp-core |
| In-process (client and agent in one JVM) | `InMemoryTransportPair.clientTransport()` | `InMemoryTransportPair.agentTransport()` | acp-core; in Spring Boot, Micronaut and Quarkus, `transport.type=in-process` on the agent wires both and gives the application its client |
| WebSocket | `WebSocketAcpClientTransport` | `StreamableHttpAcpAgentTransport` (upgrade on the same path), or the framework's own server | acp-core / acp-streamable-http-jetty; on the application's server: acp-http-servlet, acp-http-webflux, acp-quarkus, acp-micronaut |
| Streamable HTTP | `StreamableHttpAcpClientTransport` | `StreamableHttpAcpAgentTransport`, or the framework's own server | acp-core / acp-streamable-http-jetty; on the application's server: acp-http-servlet, acp-http-webflux, acp-quarkus, acp-micronaut |
| Streamable HTTP and WebSocket in your own Servlet 6 container | `StreamableHttpAcpClientTransport`, `WebSocketAcpClientTransport` | `StreamableHttpAcpServlet` (WebSocket where the container has Jakarta WebSocket 2.1) | acp-core / acp-http-servlet |
| Streamable HTTP and WebSocket in a Spring WebFlux application | `StreamableHttpAcpClientTransport`, `WebSocketAcpClientTransport` | `AcpWebFluxHost` (a `RouterFunction`) | acp-core / acp-http-webflux |

#### Logging and sensitive data

Two of the SDK's loggers can carry message content or other sensitive data:

- **The agent's standard error.** `StdioAcpClientTransport` logs every line the agent process
  writes to standard error at INFO on the logger `com.agentclientprotocol.sdk.client.transport.agent-stderr`,
  unfiltered. An agent's diagnostics can carry sensitive data (paths, prompts, account details).
  Silence it by setting that logger's level to `WARN` or `OFF`, or route the lines yourself with
  `setStdErrorHandler`.
- **DEBUG and TRACE.** At DEBUG and TRACE, loggers under `com.agentclientprotocol.sdk` log message
  payloads in full: the stdio client's sent and received lines, the sessions' messages, and the
  session updates the framework integrations log by default. Do not enable them where logs are
  shipped or retained.

---

## Building

```bash
./mvnw compile      # Compile
./mvnw test         # Run tests
./mvnw verify       # Run unit tests + integration tests
./mvnw install      # Install to local Maven repository
```

### Coverage

`./mvnw verify` writes a JaCoCo coverage report for each module to
`<module>/target/site/jacoco/index.html`, and fails if a module's line or branch coverage drops
below the floor declared in its `pom.xml` (measured coverage less 2 points). Each module counts
only its own classes, covered by its own tests. A module whose JDK 21 build covers more (its
virtual-thread code runs only there) also declares JDK 21 floors, which a JDK 21 build checks
instead. The classes that choose between virtual threads
(JDK 21 and later) and platform threads (JDK 17) must have every branch covered on whichever JDK
builds, so CI's JDK 17 and JDK 21 builds each prove both choices. When running a subset of tests
under `verify` (`-Dtest=...`), add `-Djacoco.skip` to skip the gate.

### Integration Tests

Integration tests connect to real ACP agents and require additional setup:

```bash
# Gemini CLI integration tests (requires API key and gemini CLI)
export GEMINI_API_KEY=your_key_here
./mvnw verify -pl acp-core
```

**Test Categories:**
| Type | Command | Count | Requirements |
|------|---------|-------|--------------|
| Unit tests | `./mvnw test` | 370+ | None |
| Clean shutdown IT | `./mvnw verify` | 4 | None |
| Gemini CLI IT | `./mvnw verify` | 5 | `GEMINI_API_KEY`, `gemini` CLI in PATH |

### Mutation Testing

The `pit` profile runs [PIT](https://pitest.org) mutation testing over acp-core's protocol core
(the client and agent session classes, their shared request/response plumbing, and the `json`
package). It is not part of the default build:

```bash
./mvnw -Ppit -pl acp-core -am test                         # DEFAULTS mutators, about 3 minutes
./mvnw -Ppit -pl acp-core -am test -Dpit.mutators=STRONGER # larger mutator set
./mvnw -Ppit -pl acp-core -am test -Dpit.threads=8         # more threads on a larger machine
```

The report is written to `acp-core/target/pit-reports/index.html`. The run fails if the mutation
score drops below the profile's `mutationThreshold`. The `Mutation testing (PIT)` workflow runs the
profile on demand and uploads the report.

## Testing Your Code

Use the mock utilities for testing:

```java
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.test.*;

// Connect a client and an agent in this JVM (acp-core's in-process transport)
InMemoryTransportPair pair = InMemoryTransportPair.create();

// Use pair.clientTransport() for client, pair.agentTransport() for agent
MockAcpClient mockClient = MockAcpClient.builder(pair.clientTransport())
    .fileContent("/test.txt", "test content")
    .build();
```

---

## Tutorial

For a hands-on, progressive introduction to the SDK, see the **[ACP Java Tutorial](https://github.com/markpollack/acp-java-tutorial)** -- client basics, agent development, streaming, testing, IDE integration, and Spring Boot, Quarkus and Micronaut agents served in process.

## ACP Ecosystem

This SDK is part of the [Agent Client Protocol](https://agentclientprotocol.com/) ecosystem.

**Other ACP SDKs:** [Kotlin](https://github.com/agentclientprotocol/kotlin-sdk) | [Python](https://github.com/agentclientprotocol/python-sdk) | [TypeScript](https://github.com/agentclientprotocol/typescript-sdk) | [Rust](https://github.com/agentclientprotocol/rust-sdk)

**Editor ACP docs:** [Zed](https://zed.dev/docs/ai/external-agents) | [JetBrains](https://www.jetbrains.com/help/ai-assistant/acp.html) | [VS Code](https://github.com/formulahendry/vscode-acp)

**ACP directories:** [Agents](https://agentclientprotocol.com/overview/agents) | [Clients](https://agentclientprotocol.com/overview/clients) | [Protocol spec](https://agentclientprotocol.com/protocol/overview)

## Versioning

This SDK tracks the [ACP protocol](https://agentclientprotocol.com/), which is evolving. We don't promise strict semver — when the protocol changes, the SDK changes. What we do commit to:

- **Every breaking change is documented** in release notes. Nothing breaks silently.
- **Deprecate before remove** where feasible.
- **`@UnstableAcpApi`** marks protocol elements from `schema.unstable.json` — the most likely to change. But even stable APIs may change when the protocol requires it.

If you need a stable target, pin to an exact version.

## Releases

A release candidate must have a green CI Build (`ci.yml`: JDK 17 and JDK 21 with Error Prone and NullAway, and
Lincheck at scale) and a green [framework smoke matrix](integration-testing/README.md#framework-smoke-matrix)
(`framework-smoke.yml`: Spring Boot, Micronaut and Quarkus against the TypeScript SDK) on the commit being released
before `release.yml` is dispatched. `release.yml` then builds and publishes that commit without running the tests
again; its `run_tests` input runs them first when a release needs it.

### 0.85.0 (Current — [Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

A client can reach an agent behind authentication: `header("X-Secret-Key", key)` on the Streamable HTTP and WebSocket
client transports, or `header("Authorization", () -> "Bearer " + tokens.current())` for a token that changes, read
for every request; in Spring Boot, Quarkus and Micronaut, a `transport.http.headers.*` or
`transport.websocket.headers.*` property (contributed by @cepage,
[#17](https://github.com/agentclientprotocol/java-sdk/pull/17)). `PromptResponse.usage()`
returns the token usage an agent reports for the turn, as an unstable API (contributed by @wufei-png,
[#21](https://github.com/agentclientprotocol/java-sdk/pull/21)). Two changes are **Breaking**: `PromptResponse` has a
new `usage` component, and `AcpClientSettings.Http` and `.WebSocket` a new `headers` one (see
[CHANGELOG.md](CHANGELOG.md)).

### 0.84.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

`cancel` now sends `session/cancel` before it answers the session's pending permission requests, so an agent learns
its turn was cancelled before it can resume from those answers, on every transport. `AcpTurnQueue.cancelRunning`
stops a session's running turn and keeps its waiting turns queued, for a "Stop" button. `AcpForwarder.builder()` adds
`_meta` filters for each direction, and by default only W3C trace context goes up with a downstream permission request.
The client builders take `sessionSetupTimeout` for an agent that is slow to start a session. One change is
**Breaking**: `AcpClientSettings` has a new `sessionSetupTimeout` component (see [CHANGELOG.md](CHANGELOG.md)).

### 0.83.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

The signed-in user reaches agent handlers, per message, as the framework's own type: Spring Security's
`Authentication`, Quarkus' `SecurityIdentity` and micronaut-security's `Authentication`, in process and over HTTP,
or `AcpIdentity` in framework-free code. Sessions belong to their creator. `AcpCaller` names who sent each request in
`_meta`, and a turn passes it on to its permission requests. In process, messages are handed over on the SDK's own
delivery threads, so no request's thread state reaches another's handler. New: `acp-turn-queue` (prompts to a busy
session wait their turn), `AcpForwarder` (an agent that forwards its turns to another agent, such as an agentic CLI),
and `userResponseTimeout` (a separate timeout for requests that wait for a person). Micronaut serves ACP over HTTP on
its own server. Some 0.82.0 behaviour changes on purpose: [CHANGELOG.md](CHANGELOG.md) marks each **Breaking** change.

### 0.82.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

An `@AcpAgent` runs in the application's own JVM with one property, `transport.type=in-process`, in Spring
Boot, Micronaut and Quarkus: the integration serves the agent in process and gives the application an
initialized `AcpSyncClient`, with handler beans for session updates (`AcpSessionUpdateHandler`) and permission
requests (`AcpPermissionHandler`). `@AcpAgent` alone makes a class a bean in all three; Micronaut needs the new
`acp-micronaut-processor` on its annotation processor path. acp-core adds the supported in-process transport,
`InMemoryTransportPair`; the acp-test copy is removed. Some 0.81.0 behaviour changes on purpose:
[CHANGELOG.md](CHANGELOG.md) marks each **Breaking** change.

### 0.81.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

The client refuses, before sending, what stable ACP v1 forbids it to send: an unspoken protocol version
(new `AcpVersionException`), a `terminal` auth method, unadvertised HTTP/SSE MCP servers and prompt blocks,
and relative `cwd` / `additionalDirectories` paths; `session/cancel` answers pending permission requests
`cancelled`. The agent omits `boolean` config options from clients that did not advertise them. Spring
Framework 7.0.10 and Spring Boot 4.1.2 clear two critical WebFlux advisories. The whole-specification audit
is published in [`protocol-conformance/`](protocol-conformance/AUDIT-REPORT.md); [CHANGELOG.md](CHANGELOG.md)
has the details and the known issues.

### 0.80.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Every stable ACP v1 method and type on both client and agent, with an annotation model that
derives what an agent advertises from its handlers. Spring Boot, Quarkus and Micronaut
integrations on one framework-neutral module (`acp-integration`). Streamable HTTP and WebSocket
served by the application's own server (servlet, WebFlux, Quarkus) or by the SDK's listener, which
binds loopback by default; browser origins are checked, and idle or never-initialized WebSockets
are closed. This release breaks the API in places: [CHANGELOG.md](CHANGELOG.md) has every break,
its migration and the known issues.

### 0.18.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Remote agents: the Streamable HTTP and WebSocket transport from the ACP RFD, contributed by
@kamikaz1k, on plain `http://` (HTTP/2 over cleartext) and `https://`, with a new
`acp-streamable-http-jetty` module for the agent side. Single-turn enforcement is per session.
Fixes the Spring Boot "unicast" client failure (a second client on one transport now fails fast)
and the multi-prompt wedge under CPU contention (#14). Unknown-field handling moved to the mapper
(#10): a bare `new ObjectMapper()` is now strict. `acp-core` no longer contains a JSON
implementation: choose `acp-json-jackson2` or `acp-json-jackson3` (see [Installation](#installation)).

### 0.17.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Wire-format correction with no API change: every polymorphic discriminator (`type`, `sessionUpdate`,
`outcome`) was written twice, which Jackson-based peers tolerated and strict parsers rejected. It is
now written exactly once and still populated on deserialization.

### 0.16.1 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Release-tooling patch preserving the 0.16 protocol and public API surface: every artifact ships a
consumer-scoped CycloneDX SBOM, and release tags point at commits carrying the released version.

### 0.16.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Maintenance release preserving the 0.15 protocol and public API surface while advancing Reactor to
3.8.7, Jackson to 2.22.2, Jetty to 12.1.12, and the compatible stable test and release toolchain.
It includes the notification-ordering, graceful-drain, dependency-security, license, and integration
test corrections delivered in 0.15.0.

### 0.15.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Correctness and supply-chain hygiene with no protocol or public API changes. Incoming notifications
are delivered in order, graceful close drains queued notifications, integration tests execute, and
published artifacts carry the verbatim Apache 2.0 license and notice.

### 0.14.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

Protocol currency: catching up to ACP spec v0.13.6 (June 2026). Supersedes the never-published 0.13.0.

New stable methods: `logout`, `session/delete`; the session config-option API (`session/set_config_option`, `session/set_mode`) is promoted to stable.

New unstable methods (marked `@UnstableAcpApi`): provider configuration — `providers/list`, `providers/set`, `providers/disable`.

Also: `additionalDirectories` workspace roots on session requests; per-chunk `messageId` on streamed chunks with `sendMessage`/`sendThought` overloads. The session-model API is deprecated for removal — use `session/set_config_option` with a `"model"` category instead. Jackson aligned to 2.21.2; WebSocket max message size raised to 4 MB.

### 0.12.0 ([Maven Central](https://central.sonatype.com/artifact/com.agentclientprotocol/acp-core))

New stable methods: `session/list`, `session/close`, `session/resume` ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-20-session-management))

New unstable methods (marked `@UnstableAcpApi`): `elicitation/create`, `elicitation/complete` ([tutorial](https://github.com/markpollack/acp-java-tutorial/tree/main/module-31-elicitation)), `session/fork`, `session/set_config_option` (elicitation is stable since 0.80.0)

New `@UnstableAcpApi` annotation for protocol stability signaling (CLASS retention, aligns with JDK `@PreviewFeature`)

### 0.11.0
- Client and Agent SDKs with async/sync APIs
- Stdio and WebSocket transports
- Capability negotiation, structured error handling
- Full protocol compliance (all SessionUpdate types, MCP configs, `_meta` extensibility)
