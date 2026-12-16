# ACP Spring Boot

Spring Boot 4.1 autoconfiguration for the ACP Java SDK. It serves your `@AcpAgent` bean over stdio,
Streamable HTTP or WebSocket, and it builds an ACP client from `spring.acp.client.*`. Two modules:

- `acp-spring-boot-starter`, the one to depend on. It brings this module, `acp-agent-support` and
  `spring-boot-starter`.
- `acp-spring-boot-autoconfigure`, this module: the autoconfiguration classes and the
  `spring.acp.*` properties, in package `com.agentclientprotocol.sdk.spring.boot.autoconfigure`
  (`.agent`, `.client`).

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-spring-boot-starter</artifactId>
    <version>${acp.version}</version>
</dependency>
<!-- Only for an agent served over HTTP (spring.acp.agent.transport.type=http or websocket), one of:
     acp-http-servlet (a servlet web application), acp-http-webflux (a reactive one) or
     acp-streamable-http-jetty (no web server: the SDK's own listener) -->
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-http-servlet</artifactId>
    <version>${acp.version}</version>
</dependency>
```

The starter has the SDK's version. Do not pin the other SDK modules to a version of their own: the
starter brings the matching ones. The client's stdio, WebSocket and Streamable HTTP transports are
in `acp-core`, so a client needs nothing more. Only an agent served over HTTP needs one more
module, by application type: `acp-http-servlet` in a servlet web application (Spring MVC),
`acp-http-webflux` in a reactive one, `acp-streamable-http-jetty` in an application without a web
server (see [Transports](#transports) below). The SDK's Jackson 3 module is on the classpath, and
the SDK chooses it over Jackson 2 (see the root [README](../README.md#installation)).

## An agent

Annotate one bean `@AcpAgent`. Its handler methods, their parameters and their return types are
those of [`acp-agent-support`](../acp-agent-support/README.md).

```java
@Component
@AcpAgent(name = "echo", version = "1.0.0")
public class EchoAgent {

    @Prompt
    public PromptResponse prompt(PromptRequest request, SyncPromptContext context) {
        context.sendMessage("Echo: " + request.text());
        return PromptResponse.endTurn();
    }
}

@SpringBootApplication
public class AgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }
}
```

Over stdio (the default), standard output carries the protocol, so nothing else may write to it.
The transport's threads are daemon threads, so keep the application alive:

```properties
spring.main.keep-alive=true
spring.main.banner-mode=off
# Spring Boot's console logging writes to standard output: turn it off, log to a file,
# or configure a logback-spring.xml whose console appender has <target>System.err</target>
logging.console.enabled=false
logging.file.name=agent.log
```

When the client closes the agent's standard input and every answer has been written, the agent
closes the application context, and the process exits 0
(`spring.acp.agent.shutdown-on-transport-end`).

- **Finding the bean.** The autoconfiguration finds the bean by its `@AcpAgent` annotation. Make
  the class a bean (`@Component`, or a `@Bean` method). The handler methods are read from the
  bean's own class, so a bean proxied by Spring AOP (CGLIB) is served with its advice. More than
  one `@AcpAgent` bean fails the startup with "Found 2 @AcpAgent beans [...]", naming them. An
  application without one, such as a client, gets no agent and no agent transport.
- **One bean for every session.** Over HTTP each connection gets its own agent, and every one of
  them calls the same bean. Make its handler methods thread-safe, and keep per-session state keyed
  by session ID.
- **Extension beans.** `AcpInterceptor`, `ArgumentResolver` and `ReturnValueHandler` beans are
  added to the agent in bean order.
- **Your own beans win.** An `AcpAgentTransport` bean of your own replaces the stdio or in-process
  transport, for example the agent side of an `InMemoryTransportPair`
  (`com.agentclientprotocol.sdk.agent.transport`, in acp-core) in a test. An `AcpAgentFactory`, a
  `StreamableHttpAcpAgentTransport`, or a bean named `acpServletRegistration` of your own replaces
  the one the autoconfiguration creates.
- **Lifecycle.** The agent starts with the context and stops with it, waiting at most 30 seconds
  for a graceful stop.

## A client

Set one transport's command or URI, and the application gets an `AcpAsyncClient` and an
`AcpSyncClient`. The sync client is a facade over the async one, so both share one session on one
connection. Inject either.

```properties
spring.acp.client.transport.stdio.command=my-agent
spring.acp.client.transport.stdio.args=--acp
```

```java
@Component
class SessionUpdates implements AcpClientCustomizer {
    @Override
    public void customize(AcpClient.AsyncSpec spec) {
        spec.sessionUpdateHandler(notification -> {
            if (notification.update() instanceof AgentMessageChunk chunk
                    && chunk.content() instanceof TextContent text) {
                System.out.print(text.text());
            }
            return Mono.empty();
        });
    }
}

@Component
class Ask implements CommandLineRunner {
    private final AcpSyncClient client;

    Ask(AcpSyncClient client) {
        this.client = client;
    }

    @Override
    public void run(String... args) {
        client.initialize();
        String sessionId = client.newSession(new NewSessionRequest("/workspace", List.of())).sessionId();
        client.prompt(new PromptRequest(sessionId, List.of(new TextContent("Hello"))));
    }
}
```

- **Connecting.** Creating the client bean connects the transport, and for stdio starts the agent
  process. `initialize()` then performs the ACP handshake.
- **Customizers.** `AcpClientCustomizer` beans (`com.agentclientprotocol.sdk.integration`, the same
  type in the Micronaut and Quarkus integrations) are applied to the client's builder in bean order.
  Register the session-update handler, the permission handler, and the file system, terminal and
  elicitation handlers there. Without a session-update handler of your own, session updates are
  logged at DEBUG, content included.
- **Logging.** DEBUG and TRACE on `com.agentclientprotocol.sdk` log message payloads in full; do not
  enable them where logs are shipped. A stdio agent's standard error is logged at INFO, unfiltered,
  on `com.agentclientprotocol.sdk.client.transport.agent-stderr`, and can carry sensitive data:
  set `logging.level.com.agentclientprotocol.sdk.client.transport.agent-stderr=WARN` to silence it.
- **Capabilities.** The client advertises none by default. Turn one on with its
  `spring.acp.client.capabilities.*` property and register its handler in a customizer. A
  capability turned on without its handler fails the startup, naming the property.
- **Closing.** When the context closes, the client is closed once. Pending notifications are
  delivered, waiting at most the request timeout plus 10 seconds, then the transport is closed.
- **Your own beans win.** An `AcpClientTransport`, `AcpAsyncClient` or `AcpSyncClient` bean of your
  own replaces the one the autoconfiguration creates.

The handler beans of the next section, `AcpSessionUpdateHandler` and `AcpPermissionHandler`,
apply to this client as well; without a permission handler, the agent's permission requests are
refused. An `AcpClientCustomizer` that registers its own permission handler replaces the refusal, but
not a bean as well.

## In process: the agent and the application's own client

An application that drives its own agent, a web endpoint that answers by prompting it for
instance, serves the agent in process with one property:

```yaml
spring:
  acp:
    agent:
      transport:
        type: in-process
```

The `@AcpAgent` class needs no `@Component`: every `@AcpAgent` class in the application's packages
(those of its `@SpringBootApplication`) is a bean, constructed with its dependencies injected, and an
application serves one. The starter then connects the application's `AcpSyncClient` and
`AcpAsyncClient` to it over an `InMemoryTransportPair` and initializes the client once the agent has
started, so inject the client and open sessions:

```java
@RestController
class ClaimsController {

    private final AcpSyncClient client;

    ClaimsController(AcpSyncClient client) {
        this.client = client;
    }
    // client.newSession(...), client.prompt(...)
}
```

The client gets the `spring.acp.client.*` timeouts and capabilities, and the application's handler
beans:

```java
@Component
class Chat implements AcpSessionUpdateHandler {         // every bean receives every update
    public void onSessionUpdate(AcpSchema.SessionNotification notification) { ... }
}

@Component
class Approvals implements AcpPermissionHandler {       // at most one; without it, requests are refused
    public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) { ... }
}
```

Both may block. Without an `AcpPermissionHandler` bean the client refuses every permission request,
choosing the agent's reject option. When the context closes, the agent stops, the client closes,
and an `AutoCloseable` agent bean is closed. The end of the in-process connection never closes the
context: `spring.acp.agent.shutdown-on-transport-end` applies to stdio only. Setting a
`spring.acp.client.transport.*` property as well fails the startup, since the application's client
is the in-process one.

**The signed-in user reaches the agent.** With Spring Security in the application, the user of the
request that sends reaches the agent's handler, though the one client serves every user: the
client captures the `Authentication` of the sending thread (or of the reactive chain), and the
agent's handler runs with it in the `SecurityContextHolder`, cleared after. The handler's thread
holds nothing of the request whose thread handed it the message, which in process may be another
user's: with Micrometer context propagation, what an executor carried over (Spring's
`ContextPropagatingTaskDecorator`: request attributes, locale, MDC, the current observation) is
cleared for the handler and restored after. A handler method takes the user as a parameter, and
method security on the agent bean decides on it (enable it with `@EnableMethodSecurity`):

```java
@AcpAgent
public class ClaimsAgent {

    @Prompt
    @PreAuthorize("hasRole('ADJUSTER')")
    public PromptResponse prompt(PromptRequest request, Authentication user, SyncPromptContext context) {
        Attributed<RequestPermissionResponse> answer = context.client().requestPermissionAttributed(payout);
        // answer.identity() is the supervisor who approved; user is the adjuster whose turn it is
        return PromptResponse.endTurn();
    }
}
```

A permission request a person answers later, on their own request, goes through an `AcpReply`: the
permission handler parks it, and the answering request completes it, as its own user:

```java
@Component
class Approvals implements AcpPermissionHandler {
    final BlockingQueue<AcpReply<RequestPermissionResponse>> waiting = new LinkedBlockingQueue<>();

    public RequestPermissionResponse onPermissionRequest(RequestPermissionRequest request) {
        AcpReply<RequestPermissionResponse> reply = AcpReply.create();
        waiting.add(reply);
        return reply.await();
    }
}

@PostMapping("/approvals")
void approve() {   // alice's request
    approvals.waiting.remove().complete(new RequestPermissionResponse(new PermissionSelected("allow")));
}
```

A session belongs to the user who created it; a request on another user's session is refused
(`-32002`). Declare an `AcpSessionAccess` bean to let the members of a shared conversation in, and an
`AcpAuthenticationMapper` bean to set the issuer when tokens come from more than one. Over HTTP the
same holds per request: each request's `Authentication` reaches the handler, and a connection is bound
to the user who opened it.

## Transports

### Agent: `spring.acp.agent.transport.type`

| Value | Where the agent is served |
|---|---|
| `stdio`, or unset | Standard input and output. A web application serves the agent on stdio too, unless you set `http`. |
| `http` | ACP Streamable HTTP, with WebSocket upgrades on the same path. It needs `acp-http-servlet` in a servlet web application, `acp-http-webflux` in a reactive (WebFlux) one, or `acp-streamable-http-jetty` for the SDK's own listener; without any of them the startup fails, naming them. See the next table for where it is served. |
| `websocket` | The same as `http`. |
| `in-process` | In the application's own JVM, to the application's own client: see [In process](#in-process-the-agent-and-the-applications-own-client). |

The value is read in any case. With `http` or `websocket`, the kind of application decides where
the endpoint runs:

| Application | Endpoint |
|---|---|
| Servlet web application (Spring MVC) | `StreamableHttpAcpServlet` (`acp-http-servlet`), mounted on the application's own server at `spring.acp.agent.transport.http.path` (`server.port`, `server.address`, its TLS): Streamable HTTP, SSE and WebSocket upgrades on that one path, with no second server. Requests go through the application's filter chain, so Spring Security, observations and access logs apply to `/acp`, the WebSocket handshake included, and the authenticated principal reaches the endpoint. The endpoint is an `AcpHttpEndpoint` bean the application may wrap or replace. The `listener.*` properties are ignored. |
| Not a web application | The SDK's Jetty listener (`StreamableHttpAcpAgentTransport`) on `spring.acp.agent.transport.http.listener.port`: HTTP/1.1, cleartext HTTP/2 and WebSocket upgrades on one path. It starts with the context and stops with it, waiting at most 30 seconds. |
| Reactive web application (WebFlux) | `AcpWebFluxHost` (`acp-http-webflux`): a `RouterFunction` bean named `acpRouterFunction` that routes `spring.acp.agent.transport.http.path` on the application's own server (`server.port`, `server.address`, its TLS; Reactor Netty by default) to the endpoint: Streamable HTTP, SSE and WebSocket upgrades on that one path, with no second server. Requests go through the application's `WebFilter`s, so a `SecurityWebFilterChain`, observations and access logs apply to `/acp`, the WebSocket handshake included, and the authenticated principal reaches the endpoint. The endpoint is an `AcpHttpEndpoint` bean the application may wrap or replace; a `RouterFunction` bean named `acpRouterFunction` of its own replaces the route. Without `acp-http-webflux` on the classpath the startup fails, naming it. The `listener.*` properties are ignored. |

**One HTTP module per application type.** A servlet web application adds `acp-http-servlet`; a
reactive (WebFlux) web application adds `acp-http-webflux`; an application without a web server
adds `acp-streamable-http-jetty` (the SDK's own listener). The starter brings none of them. A servlet web application on Tomcat 11 whose classpath puts a Jakarta
WebSocket API older than 2.2 ahead of Tomcat's fails at startup naming the fix, since Tomcat would
otherwise fail every WebSocket send.

**Securing `/acp`.** The endpoint has no authentication of its own; protect its path in your
`SecurityFilterChain` as any other. ACP clients are not browsers, so exempt the path from CSRF; the
endpoint itself refuses browser requests from foreign origins:

```java
@Bean
SecurityFilterChain acpSecurity(HttpSecurity http) throws Exception {
    return http.authorizeHttpRequests(requests -> requests.requestMatchers("/acp").authenticated())
        .httpBasic(Customizer.withDefaults())
        .csrf(csrf -> csrf.ignoringRequestMatchers("/acp"))
        .build();
}
```

In a reactive application the same goes into a `SecurityWebFilterChain`; the principal Spring
Security authenticated reaches the endpoint (`AcpHttpExchange.principal()`) there too:

```java
@Bean
SecurityWebFilterChain acpSecurity(ServerHttpSecurity http) {
    return http.authorizeExchange(exchanges -> exchanges.pathMatchers("/acp").authenticated()
            .anyExchange().permitAll())
        .httpBasic(Customizer.withDefaults())
        .csrf(csrf -> csrf.requireCsrfProtectionMatcher(
                new NegatedServerWebExchangeMatcher(ServerWebExchangeMatchers.pathMatchers("/acp"))))
        .build();
}
```

**Shutdown.** Each client connection holds an open SSE response or WebSocket, which Spring
Boot's graceful shutdown counts as an active request and would wait for, up to
`spring.lifecycle.timeout-per-shutdown-phase` (30 seconds by default). A `SmartLifecycle` in the
default phase therefore drains the endpoint first: SSE streams get a closing comment and complete,
WebSockets close with 1001 (going away). It stops before graceful shutdown and the web server do.

**Compression.** With `server.compression.enabled`, `text/event-stream` is taken out of the
compressed MIME types, on a servlet and a reactive server alike: a compressed SSE stream is held
back until the compressor's buffer fills.

**A reactive application.** Add `acp-http-webflux` beside the starter and
`spring-boot-starter-webflux`; the properties are the same `spring.acp.agent.transport.*` keys:

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-http-webflux</artifactId>
    <version>${acp.version}</version>
</dependency>
```

On Reactor Netty the route raises Netty's WebSocket frame limit above
`spring.acp.agent.transport.http.max-post-body-size`, so an oversized message is closed with 1009
by the endpoint. On Tomcat or Jetty as a WebFlux server, the container's own WebSocket message
limit applies first (Tomcat 8 KB, Jetty 64 KB), so larger messages close with 1009 there; use
Reactor Netty, or a servlet application, for large WebSocket messages. WebFlux reports no
completion per WebSocket frame, so the route sends a frame only when the server asks for one:
a client that stops reading fills the endpoint's bounded send queue, and the socket closes with
1011, as on every host.

**Known issue: WebFlux on Jetty.** Jetty's connection idle timeout, 30 seconds by
default, closes an ACP WebSocket after 30 seconds without traffic, well before
`spring.acp.agent.transport.http.web-socket-idle-timeout`. Set
`server.jetty.connection-idle-timeout` (for example `30m`), or use Reactor Netty, the default
server for WebFlux.

### Client: `spring.acp.client.transport.*`

| Transport | Set | Client transport |
|---|---|---|
| `stdio` | `stdio.command`, with `stdio.args` and `stdio.env.*` | `StdioAcpClientTransport`: starts the agent process |
| `websocket` | `websocket.uri`, such as `ws://localhost:8080/acp` | `WebSocketAcpClientTransport` |
| `http` | `http.uri`, such as `http://localhost:8080/acp` | `StreamableHttpAcpClientTransport` |

The rules for choosing one, the same in every framework integration:

- With none of `type`, `stdio.command`, `websocket.uri` and `http.uri` set, the application gets no
  transport and no client.
- `type` unset: the transport is the one whose command or URI is set. With more than one set, the
  startup fails, naming them.
- `type` set: it wins. If its own command or URI is missing, the startup fails, naming that
  property.

The SDK's listener and an agent mounted as a servlet both take `websocket` and `http` clients.

An agent behind authentication takes its headers from properties:

```yaml
spring.acp.client.transport.http:
  uri: https://agents.example.com/acp
  headers:
    X-Secret-Key: ${GOOSE_SECRET_KEY}
```

For a token that changes, declare the transport bean yourself and give it a supplier, read for every request:
`new StreamableHttpAcpClientTransport(uri).header("Authorization", () -> "Bearer " + tokens.current())`.

## Properties

Durations take Spring's forms (`30s`, `500ms`, `PT1M`), and sizes take `DataSize` forms (`16MB`).
Most properties have no default of their own: unset, they keep the SDK's default, shown here. A
value the SDK refuses, such as a negative duration, fails the startup.

### `spring.acp.agent.*`

| Property | Default | Meaning, and what it maps to |
|---|---|---|
| `enabled` | `true` | Serve the `@AcpAgent` bean. `false`: see [Switching off](#switching-off). |
| `request-timeout` | `60s` (SDK) | How long a request the agent sends to the client, such as a file read or a terminal call, waits for its answer; also a permission or elicitation request unless `user-response-timeout` is set. `AcpAgentSupport.Builder.requestTimeout`. |
| `user-response-timeout` | the request timeout (SDK) | How long a request that waits for the user, a permission request or an elicitation, waits for the answer. A person may take minutes while a file read should fail fast, so set this longer than `request-timeout`. `0` for no limit. `AcpAgentSupport.Builder.userResponseTimeout`. |
| `cancel-grace-period` | `60s` (SDK) | How long a `@Prompt` method has to return after `session/cancel`. When it passes, the agent answers the prompt `cancelled` itself and interrupts the method's thread. `0` for no limit. `AcpAgentSupport.Builder.cancelGracePeriod`. |
| `max-prompt-duration` | none (SDK) | How long a prompt turn may run before the agent answers it with error `-32800`. `0` for no limit. `AcpAgentSupport.Builder.maxPromptDuration`. |
| `shutdown-on-transport-end` | `true` | Close the application context when the stdio transport ends on its own: the client closed the agent's standard input and every answer has been written. Stdio only: the end of the in-process connection, of another `AcpAgentTransport` bean of your own, or of a client's HTTP connection never closes the context. `AcpAgentSettings.shutsDownWhenEnded`. |
| `handler-executor` | unset | The executor the handler methods run on; see [Handler executor](#handler-executor-and-virtual-threads). `AcpAgentSupport.Builder.handlerExecutor`. |
| `transport.type` | `stdio` | `stdio`, `http`, `websocket` or `in-process`, in any case; see [Transports](#transports) and [In process](#in-process-the-agent-and-the-applications-own-client). |
| `transport.http.path` | `/acp` | The endpoint's path, on the application's server or on the listener. |
| `transport.http.max-post-body-size` | `16MB` (SDK) | The largest inbound message. A larger POST body is answered 413, and a larger WebSocket text message closes the connection. Transport option `maxPostBodyBytes`. |
| `transport.http.keep-alive-interval` | `15s` (SDK) | Interval between keep-alive comments on open SSE streams. `0` turns them off. Transport option `keepAliveInterval`. |
| `transport.http.mailbox-capacity` | `1024` (SDK) | Events one SSE stream keeps while no client is reading it, for the client's reconnect. One more closes the connection. Transport option `mailboxCapacity`. |
| `transport.http.max-pending-sse-events` | `1024` (SDK) | Events queued for a client reading an SSE stream. One more detaches that client and keeps the events for its next GET. Transport option `maxPendingSseEvents`. |
| `transport.http.max-web-socket-pending-frames` | `1024` (SDK) | Frames queued for one WebSocket connection. One more closes it. Transport option `maxWebSocketPendingFrames`. |
| `transport.http.max-provisional-sessions` | `64` (SDK) | Session streams a connection may open before the agent knows the session, as before `session/load`. A further one is refused. Transport option `maxProvisionalSessions`. |
| `transport.http.shutdown-timeout` | `5s` (SDK) | How long closing the endpoint waits for its connections to close gracefully before closing the rest at once. Transport option `shutdownTimeout`. |
| `transport.http.web-socket-idle-timeout` | `30m` (SDK) | How long a WebSocket connection may pass no frame in either direction before the endpoint closes it (1001). Transport option `webSocketIdleTimeout`. |
| `transport.http.initialize-timeout` | `30s` (SDK) | How long a connection has to complete `initialize`: a WebSocket that has not sent it is closed (1008), and a POST `initialize` the agent has not answered is answered 500. Transport option `initializeTimeout`. |
| `transport.http.allowed-origins` | none | Browser origins accepted besides `http(s)://localhost`, `127.0.0.1` and `[::1]` (any port), such as `https://app.example.com`; `*` for any. Any other `Origin` is answered 403, over HTTP and on the WebSocket handshake; a request without one is served. Transport option `allowedOrigins`. |
| `transport.http.listener.host` | loopback | The address the SDK listener binds. Unset binds `127.0.0.1` and `::1` only; `0.0.0.0` exposes the agent on every interface, an explicit opt-in, since the endpoint has no authentication of its own. Ignored in a servlet web application, which uses `server.address`. Transport option `host`. |
| `transport.http.listener.port` | `8080` | The SDK listener's port. `0` picks a free one. Ignored in a servlet web application, which uses `server.port`. |
| `transport.http.listener.max-concurrent-streams-per-connection` | `1024` (SDK) | HTTP/2 streams one client connection may hold open on the listener; each open SSE stream holds one. Transport option `maxConcurrentStreamsPerConnection`. |

The agent properties map onto `AcpAgentSettings` in `acp-integration`, and the `transport.http.*`
limits onto `StreamableHttpAcpAgentTransportOptions`, which documents each range.

### `spring.acp.client.*`

| Property | Default | Meaning, and what it maps to |
|---|---|---|
| `request-timeout` | `60s` (SDK) | How long the client waits for the agent to answer a request other than a prompt. `AcpClient.AsyncSpec.requestTimeout`. |
| `prompt-timeout` | none (SDK) | How long a prompt turn may take. When it passes, `prompt` fails with a `TimeoutException` and the client sends the agent `$/cancel_request`. `0` for no limit. `AcpClient.AsyncSpec.promptTimeout`. |
| `session-setup-timeout` | the request timeout | How long `session/new`, `session/load`, `session/resume` and `session/fork` wait for their answers instead of the request timeout, for an agent slow to start a session, such as an agentic CLI started through `npx` the first time. `0` for no limit. `AcpClient.AsyncSpec.sessionSetupTimeout`. |
| `transport.type` | inferred | `stdio`, `websocket` or `http`, in any case; see [Transports](#client-springacpclienttransport). `in-process` is not a client transport: creating the client fails with an error that points to the agent's `transport.type=in-process`. Set `spring.acp.agent.transport.type=in-process` instead, which connects the application's client to its own agent. |
| `transport.stdio.command` | | The command that starts the agent process. Selects the stdio transport. |
| `transport.stdio.args` | none | The command's arguments, in order. |
| `transport.stdio.env.*` | none | Variables added to the agent process's environment. The process inherits the application's whole environment, and these add to it or replace a variable of the same name. |
| `transport.websocket.uri` | | The agent's WebSocket endpoint. Selects the WebSocket transport. |
| `transport.websocket.connect-timeout` | `10s` | How long the WebSocket handshake may take. This replaces the transport's own default. |
| `transport.websocket.headers.*` | none | Headers sent with the WebSocket handshake, such as an API key. `WebSocketAcpClientTransport.headers`. |
| `transport.http.uri` | | The agent's Streamable HTTP endpoint. Selects the HTTP transport. |
| `transport.http.headers.*` | none | Headers sent on every request, such as an API key. A header the transport sets itself (`Content-Type`, `Accept`, `Acp-*`) or the JDK refuses fails the startup. `StreamableHttpAcpClientTransport.headers`. |
| `capabilities.read-text-file` | `false` | Advertise `fs/read_text_file`. Needs a read-file handler. |
| `capabilities.write-text-file` | `false` | Advertise `fs/write_text_file`. Needs a write-file handler. |
| `capabilities.terminal` | `false` | Advertise the `terminal/*` methods. Needs the terminal handlers. |
| `capabilities.elicitation-form` | `false` | Advertise form-mode `elicitation/create`. Needs an elicitation handler. |
| `capabilities.elicitation-url` | `false` | Advertise URL-mode `elicitation/create`. Needs an elicitation handler. |
| `capabilities.boolean-config-options` | `false` | Advertise that the client accepts boolean session config options. |

The client properties map onto `AcpClientSettings` in `acp-integration`. The Micronaut
(`acp.*`) and Quarkus (`quarkus.acp.*`) integrations map their own keys onto the same settings, so
each property means the same there.

## Switching off

- **Agent.** `spring.acp.agent.enabled=false` creates no agent beans: no agent factory, no stdio
  transport, no HTTP endpoint, and no agent on an `AcpAgentTransport` bean of your own. Any number
  of `@AcpAgent` beans is then allowed.
- **Client.** The client has no `enabled` property. It exists only when a
  `spring.acp.client.transport.*` property is set: leave them all unset for no client.

## Handler executor and virtual threads

`spring.acp.agent.handler-executor` chooses the threads the agent's handler methods run on:

- **Unset (the default).** With `spring.threads.virtual.enabled=true` (JDK 21 and later), the
  context's `applicationTaskExecutor`, which starts a virtual thread per handler call. Otherwise the
  SDK's pool of platform threads, on every JDK: the starter follows Spring Boot's opt-in, not the
  SDK's own default of virtual threads on JDK 21. Without virtual threads, Spring Boot's
  `applicationTaskExecutor` is a pool of 8 threads by default, which would cap the prompts served at
  once.
- **The name of an `Executor` bean.** That bean. A plain `Executor`, such as a `TaskExecutor`, is
  adapted to an `ExecutorService`, and cancelling a handler still interrupts its thread. Handler
  methods block, so the executor must allow blocking. A name that matches no bean, or a bean that
  is no `Executor`, fails the startup.
- **`none`, in any case.** The SDK's pool of platform threads.

The same opt-in decides the threads of the SDK's listener and of the WebSocket and Streamable HTTP
client transports: with virtual threads on, they run on the `applicationTaskExecutor` and create no
pool of their own (a JDK `HttpClient` keeps its one selector thread, Jetty's virtual-thread pool one
parked platform thread, and the SDK one JVM-wide timer thread, `acp-timeout`); otherwise they keep
their pools of platform threads. On JDK 21 to 23 a virtual thread that blocks inside a
`synchronized` block pins its carrier thread; JDK 24 removed that (JEP 491).

## Limitations

- **One agent per application.** A second `@AcpAgent` bean fails the startup.

## Migrating from `org.springaicommunity:acp-spring-boot-starter` 0.12.0

The former `spring-ai-community/acp-autoconfig` project is now these two modules. In short:

- Coordinates: `org.springaicommunity:acp-spring-boot-starter` becomes
  `com.agentclientprotocol:acp-spring-boot-starter`, with the SDK's version. Drop any separate ACP
  SDK version pin.
- Imports: `com.agentclientprotocol.autoconfigure.*` becomes
  `com.agentclientprotocol.sdk.spring.boot.autoconfigure.*`. `AcpClientCustomizer` moves to
  `com.agentclientprotocol.sdk.integration`.
- The `spring.acp.*` keys are unchanged, except that the listener-only agent properties move under
  `spring.acp.agent.transport.http.listener.*` and the `spring.acp.agent.transport.websocket.*`
  properties are removed.

The full list of behaviour changes is in [CHANGELOG.md](../CHANGELOG.md), in the entry "Spring Boot
autoconfiguration and starter, now part of the SDK" under Added. The SDK's other breaking changes
in that release apply too.

## See also

- The root [README](../README.md): the SDK, its modules and its transports.
- [`acp-agent-support`](../acp-agent-support/README.md): the annotation programming model.
- [`acp-micronaut`](../acp-micronaut/README.md) and [`acp-quarkus`](../acp-quarkus/README.md): the
  same integration for Micronaut and Quarkus.
- [`acp-integration`](../acp-integration/README.md): the framework-neutral half these build on.
