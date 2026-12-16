# acp-micronaut

Micronaut 4 integration for the ACP Java SDK. It serves your `@AcpAgent` bean over stdio, or
over Streamable HTTP and WebSocket on Micronaut's own HTTP server, and it builds an ACP client from
configuration. It needs Java 17+.

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-micronaut</artifactId>
    <version>${acp.version}</version>
</dependency>
<!-- Only for acp.agent.transport.type=http (Streamable HTTP and WebSocket): Micronaut's own
     server, its WebSocket API and JSON support, as in any Micronaut web application -->
<dependency>
    <groupId>io.micronaut</groupId>
    <artifactId>micronaut-http-server-netty</artifactId>
</dependency>
<dependency>
    <groupId>io.micronaut</groupId>
    <artifactId>micronaut-websocket</artifactId>
</dependency>
<dependency>
    <groupId>io.micronaut.serde</groupId>
    <artifactId>micronaut-serde-jackson</artifactId>
</dependency>
```

A stdio agent needs none of the three: without Micronaut's server on the classpath, no HTTP port
is opened.

Micronaut's annotation processor (`micronaut-inject-java`) must be on your compiler's annotation
processor path, as in any Micronaut application.

## An agent

Annotate the agent class `@AcpAgent`. With `acp-micronaut-processor` on the annotation processor
path, beside `micronaut-inject-java`, that alone makes it a singleton bean; without it, add
`@Singleton` (any bean-defining annotation works). It is an ordinary bean, so other beans are
injected into it. An agent class compiled in another module or jar needs `@Import` (see
[An agent compiled elsewhere](#in-process-the-agent-and-the-applications-own-client)).

```xml
<annotationProcessorPaths>
    <path>
        <groupId>io.micronaut</groupId>
        <artifactId>micronaut-inject-java</artifactId>
        <version>${micronaut.core.version}</version>
    </path>
    <path>
        <groupId>com.agentclientprotocol</groupId>
        <artifactId>acp-micronaut-processor</artifactId>
        <version>${acp.version}</version>
    </path>
</annotationProcessorPaths>
```

```java
@AcpAgent(name = "echo", version = "1.0.0")
public class EchoAgent {

    private final Greeter greeter;

    public EchoAgent(Greeter greeter) {
        this.greeter = greeter;
    }

    @Prompt
    public AcpSchema.PromptResponse prompt(AcpSchema.PromptRequest request, SyncPromptContext context) {
        context.sendMessage(greeter.prefix() + request.text());
        return AcpSchema.PromptResponse.endTurn();
    }
}

public final class Application {
    public static void main(String[] args) {
        // stdout carries the protocol over stdio: no banner, and log to stderr (logback.xml)
        Micronaut.build(args).mainClass(Application.class).banner(false).start();
    }
}
```

- **Finding the bean.** `AcpAgentRuntime` reads the `@AcpAgent` bean from the bean definitions
  the compiler wrote, without scanning the classpath. Exactly one such bean is allowed. With more
  than one, startup fails and names them all. An application without one, such as a client, starts
  no agent.
- **Handlers.** The handler methods, their parameters and return types are those of
  `acp-agent-support`. The `initialize` answer is derived from the class's annotations
  (`agentInfo` from `@AcpAgent`, a capability for each declared handler), also when Micronaut
  AOP advice makes the bean a generated subclass, which is then invoked so its advice runs. One bean instance serves every session, and over HTTP every connection, so
  keep per-session state keyed by session id. Handlers may also return a `Mono`, a single-value
  `Flux` or any Reactive Streams `Publisher` (its first element is the response), or a
  `CompletionStage`. acp-micronaut does not bring `micronaut-core-reactive`, so Micronaut's
  `Publishers` helper is on the classpath only if the application adds that dependency.
- **Extension beans.** Beans of type `AcpInterceptor`, `ArgumentResolver` and
  `ReturnValueHandler` are added to the agent in bean order.
- **Lifecycle.** The agent starts with the application context (`StartupEvent`) and closes
  gracefully with it.
  - **Over stdio**, the application stays up while the transport runs. When the client closes the
    agent's input and every answer has been written, the context closes and the process exits 0.
    An application that has Micronaut's HTTP server on its classpath, to serve HTTP at other
    times, should not start that server over stdio: `Micronaut.run` would, and the stopping
    server's event loops then hold the process for Netty's two-second quiet period. Start the
    context with `ApplicationContext.builder().args(args).start()` and the server only for HTTP,
    as `acp-micronaut-sample` does.
  - **Over HTTP**, the agent is served while Micronaut's server runs.
  - **In process**, see below.
  - **Closing.** After the agent has stopped, an `AutoCloseable` agent bean is closed.
  - **On SIGTERM**, the agent closes gracefully: the runtime registers a JVM shutdown hook that
    closes the agent, then the context. It does so also beside Micronaut's own hook, which
    `Micronaut.run` registers only for an embedded server it started. The two run at once, and
    the runtime's closes the context as Micronaut's does: Micronaut's HTTP server first, if it
    started, then the context. Taken in that one order, neither hook waits on the other for
    ever, and the context closes once.
  - **Closing over HTTP.** Open SSE streams end with a closing comment and in-flight prompts
    are cancelled, within `acp.agent.transport.http.shutdown-timeout`, so a stop never waits for
    a stream that does not end by itself. The drain runs as the context's stop begins, before any
    bean is destroyed, and waits until Micronaut has written each stream's end, so the closing
    comment reaches the client before Netty's event loops stop and close the connections. With
    `micronaut.lifecycle.graceful-shutdown.enabled=true` this drain runs as part of Micronaut's
    graceful shutdown. One case remains: a server with worker event loops of its own (the
    deprecated `micronaut.server.netty.worker` settings) stops them before the context when the
    server itself is stopped, as Micronaut's SIGTERM hook does, so its streams can end without the
    comment. Micronaut closes its WebSocket
    connections itself when its server stops, before any application hook runs, so a WebSocket
    client sees the connection drop (1006) rather than a 1001 close frame.
- **Over stdio, standard output is the protocol.** Turn off the banner and send every log line to
  standard error. Logback's console appender writes to standard output unless you set
  `<target>System.err</target>`.

### Agent settings (`acp.agent.*`)

| Property | Default | |
|---|---|---|
| `acp.agent.enabled` | `true` | serve the `@AcpAgent` bean |
| `acp.agent.request-timeout` | `60s` | agent-to-client requests |
| `acp.agent.user-response-timeout` | the request timeout | agent-to-client requests that wait for the user: permission and elicitation; `0s` for no limit |
| `acp.agent.cancel-grace-period` | `60s` | after `session/cancel`, the SDK answers `cancelled` itself; `0s` for never |
| `acp.agent.max-prompt-duration` | `0s` (none) | a longer prompt is answered `-32800` |
| `acp.agent.shutdown-on-transport-end` | `true` | close the context when the stdio input ends |
| `acp.agent.shutdown-timeout` | `10s` | how long closing waits for a stdio agent's graceful close, then closes it at once |
| `acp.agent.transport.type` | `stdio` | `stdio`, `http`, `websocket` (the same as `http`: both serve Streamable HTTP and WebSocket on Micronaut's server) or `in-process`, in any case |
| `acp.agent.transport.http.path` | `/acp` | the route on Micronaut's server; its port is `micronaut.server.port` |
| `acp.agent.transport.http.allowed-origins` | none | browser origins accepted besides `localhost`, `127.0.0.1` and `[::1]`; any other `Origin` is answered 403, over HTTP and on the WebSocket handshake; `*` for any |
| `acp.agent.transport.http.max-post-body-size` | SDK (16MB) | e.g. `4MB`; Micronaut's `micronaut.server.max-request-size` (10MB by default) applies first, and a WebSocket message above 16MB is closed with 1009 whatever this says |
| `acp.agent.transport.http.keep-alive-interval`, `mailbox-capacity`, `max-pending-sse-events`, `max-web-socket-pending-frames`, `max-provisional-sessions`, `shutdown-timeout`, `web-socket-idle-timeout` (30m: an idle WebSocket is closed with 1001), `initialize-timeout` (30s: a WebSocket without `initialize` is closed with 1008) | SDK | `StreamableHttpAcpAgentTransportOptions`; closing waits for the endpoint at most `shutdown-timeout` plus 5 seconds |

An application bean of type `AcpAgentTransport` replaces stdio. `shutdown-on-transport-end`
applies to the stdio transport only: the end of any other never closes the context.

### In process: the agent and the application's own client

An application that drives its own agent serves it in process with one property:

```properties
acp.agent.transport.type=in-process
```

The runtime serves the `@AcpAgent` bean on one side of an `InMemoryTransportPair` and connects the
application's `AcpSyncClient` and `AcpAsyncClient` to the other, with the `acp.client.*` timeouts
and capabilities, and initializes the client once the agent has started. Inject the client and
open sessions. The application's handler beans receive the agent's updates and answer its
permission requests:

```java
@Singleton
class Chat implements AcpSessionUpdateHandler {         // every bean receives every update
    public void onSessionUpdate(AcpSchema.SessionNotification notification) { ... }
}

@Singleton
class Approvals implements AcpPermissionHandler {       // at most one; without it, requests are refused
    public AcpSchema.RequestPermissionResponse onPermissionRequest(AcpSchema.RequestPermissionRequest request) { ... }
}
```

Both may block. Closing the context closes the client, stops the agent and closes an
`AutoCloseable` agent bean; the end of the in-process connection never closes the context.
Setting an `acp.client.transport.*` property as well fails the startup.

**An agent compiled elsewhere.** Micronaut writes bean definitions only for the sources it
compiles, so the processor maps `@AcpAgent` only there. When the agent class comes from a module
built without Micronaut's processors, or from a library jar, import its package on one of the
application's own classes; with `acp-micronaut-processor` on the application's processor path, the
imported `@AcpAgent` class becomes a singleton bean as well:

```java
@Import(packages = "com.example.claims.agent")   // io.micronaut.context.annotation.Import
public class Application { ... }
```

## Over HTTP, on Micronaut's own server

```properties
acp.agent.transport.type=http
```

With `http` (or `websocket`), the agent is a route of the application's own HTTP server: Streamable
HTTP (POST, GET for the SSE streams, DELETE) and WebSocket upgrades on one path,
`acp.agent.transport.http.path` (`/acp` by default), on `micronaut.server.port`. There is no second
port and no listener of the SDK's own. Micronaut's filters run in front of it like any other
route, so `micronaut-security`, CORS, TLS, access logs and metrics apply. Each connection gets one
agent, created from the same `@AcpAgent` bean. The endpoint refuses browser requests from foreign
origins (`allowed-origins`). Startup fails, naming the modules, when the application lacks
`micronaut-http-server-netty` or `micronaut-websocket`.

**Securing `/acp` with micronaut-security.** Protect the path as any other route. With HTTP basic
authentication and an `HttpRequestAuthenticationProvider` bean of the application's:

```properties
micronaut.security.intercept-url-map[0].pattern=/acp
micronaut.security.intercept-url-map[0].access[0]=isAuthenticated()
```

An anonymous request, or WebSocket handshake, is answered 401 before the endpoint sees it. Each
request's authenticated user (`HttpRequest.getUserPrincipal()`) reaches the handlers of the message
it delivers (see [The signed-in user](#the-signed-in-user-micronaut-security)); a WebSocket's
messages carry the user of its handshake. A connection is bound to the user of the request that
opened it, compared by issuer and subject, and the endpoint refuses (403) a later request on it from
anyone else. A token scheme such as `micronaut-security-jwt` works the same way.

**Server settings that apply.** Micronaut's own limits come first: a POST body above
`micronaut.server.max-request-size` (10MB by default) is refused by Micronaut. Micronaut closes a
WebSocket that has read or written nothing for `micronaut.server.read-idle-timeout`,
`write-idle-timeout` or `idle-timeout` (5 minutes each by default); raise them to keep the
endpoint's own 30-minute WebSocket idle timeout. SSE streams send a keep-alive comment every 15
seconds, so the idle timeouts do not close them. Micronaut compresses an SSE stream when the client
accepts gzip; each event is still flushed as it is written. The routes run on the event loop and
never block; keep `micronaut.server.thread-selection` at its default (`MANUAL`) or `AUTO`.

## The signed-in user: micronaut-security

With `io.micronaut.security:micronaut-security` on the classpath, the user Micronaut's security
authenticated reaches the `@AcpAgent`'s handlers, per message, in process and over HTTP. Nothing is
configured; without micronaut-security nothing here applies and nothing changes.

```java
@AcpAgent
class ClaimsAgent {

    private final SecurityService security;          // io.micronaut.security.utils.SecurityService

    ClaimsAgent(SecurityService security) { this.security = security; }

    @Prompt
    PromptResponse prompt(PromptRequest request, Authentication user, SyncPromptContext context) {
        if (!security.hasRole("ADJUSTER")) { ... }   // the turn's user, as in a controller
        ...
    }
}
```

**In process.** One client connection serves every user of the application, and each message goes
as the user of the request that sent it: the application's `AcpSyncClient` reads the sending
thread's user from `SecurityService` when a call starts, and a reactive call's from the request in
its Reactor context. Call the client from a controller that runs off the event loop
(`@ExecuteOn(TaskExecutors.BLOCKING)`), where Micronaut propagates the request. A permission
handler that waits for a person returns an `AcpReply` (`reply.await()`) and the application
completes it in that person's own request; the agent reads the answerer with
`context.client().requestPermissionAttributed(..)`, apart from the turn's user
(`context.getIdentity()`).

**Over HTTP.** Each POST's `Authentication`, with its roles, reaches the handlers of the message it
delivers, refreshed per request; a WebSocket's messages carry its handshake's.

**In the handler.** A handler method takes an `Authentication` parameter (or a `Principal`, or the
SDK's `AcpIdentity`); it is null for a message without a user, and for an identity the
application built itself without a micronaut-security object (`AcpIdentityContext.callAs(..)`),
for which `SecurityService` builds one from the identity's subject, roles and issuer. While the handler runs, its user is
in Micronaut's `PropagatedContext`, in a context of its own, and taken out after, so a pooled
thread never keeps it. Nothing else of the thread's context reaches the handler: in process, the
thread that hands a message over may carry another user's request, so
`ServerRequestContext.currentRequest()` is empty in a handler; read the user from
`SecurityService` or the parameters. The
module's `AcpSecurityService` replaces micronaut-security's `DefaultSecurityService`: Micronaut's own
service reads only the current HTTP request, so it would find no one in a handler, which runs on the
agent's thread, often for a request that is not the thread's. `AcpSecurityService` answers with the
handler's user inside a handler (no one for a message without a user), and as Micronaut's does
everywhere else. An application with a `SecurityService` of its own replaces this one
(`@Replaces(AcpSecurityService.class)`) and reads the handler's user from
`AcpIdentityContext.current()`.

**`@Secured` guards routes, not agent methods.** micronaut-security enforces `@Secured` on
controller routes, before the request reaches them; it does not intercept the methods of other
beans, the `@AcpAgent` among them. Guard `/acp` and the application's own controllers with it (or
`intercept-url-map`), and decide inside a handler with `SecurityService.hasRole(..)` or the
`Authentication` parameter.

**Sessions belong to their creator.** A session is its creator's: another user's request for it is
answered `-32002` (Resource not found) and a cancel from another user is dropped. An application
whose people share a conversation declares an `AcpSessionAccess` bean
(`com.agentclientprotocol.sdk.identity.AcpSessionAccess`), which replaces the check.

**Identity.** The SDK compares users by issuer and subject. The default mapping takes the
authentication's name as the subject, its roles as the authorities, and its `iss` attribute (a
JWT's issuer claim) as the issuer. Declare an `AcpAuthenticationMapper` bean
(`com.agentclientprotocol.sdk.micronaut.security`) to map differently. The module's
`AcpIdentityCapture`, `AcpIdentityScope` and `AcpIdentityMapper` beans are `@Secondary`: one of the
application's wins.

## A client

A client is configured when a transport is named: `acp.client.transport.type`, `.stdio.command`,
`.websocket.uri` or `.http.uri` is set, as in Spring Boot and Quarkus. It has three beans: the transport,
an `AcpAsyncClient`, and an `AcpSyncClient` facade over that same client, which is one session on
one connection. Creating the client bean connects its transport (for stdio, it starts the agent
process); `initialize()` then performs the ACP handshake. It closes gracefully, once, with the
context. Customize it before it is built with `AcpClientCustomizer` beans
(`com.agentclientprotocol.sdk.integration.AcpClientCustomizer`, the same type in every framework
integration), applied in `@Order`:

```java
@Singleton
class Updates implements AcpClientCustomizer {
    public void customize(AcpClient.AsyncSpec spec) {
        spec.sessionUpdateHandler(notification -> { /* ... */ return Mono.empty(); });
    }
}
```

Without a session-update handler of your own, session updates are logged at DEBUG, content
included. DEBUG and TRACE on `com.agentclientprotocol.sdk` log message payloads in full; do not
enable them where logs are shipped. A stdio agent's standard error is logged at INFO, unfiltered,
on `com.agentclientprotocol.sdk.client.transport.agent-stderr`, and can carry sensitive data: set
that logger to `WARN` in `logback.xml` to silence it.

| Property | Default | |
|---|---|---|
| `acp.client.request-timeout` | `60s` | |
| `acp.client.prompt-timeout` | none | a longer prompt turn fails and is cancelled |
| `acp.client.session-setup-timeout` | the request timeout | how long `session/new`, `session/load`, `session/resume` and `session/fork` wait instead, for an agent slow to start a session (an agentic CLI started through `npx` the first time); `0` for no limit |
| `acp.client.transport.type` | inferred | `stdio`, `websocket` or `http`, in any case. When it is unset, the transport is the only one whose command or URI is set; with several set, it is required. `in-process` is not a client transport: creating the client fails with an error that points to the agent's `transport.type=in-process`. Set `acp.agent.transport.type=in-process` instead, which connects the application's client to its own agent |
| `acp.client.transport.stdio.command`, `.args`, `.env.*` | | the agent process; `env` keys keep their case |
| `acp.client.transport.websocket.uri`, `.connect-timeout` | `10s` | `ws://host:port/acp` |
| `acp.client.transport.websocket.headers.*` | | headers sent with the handshake, such as an API key; keys keep their case |
| `acp.client.transport.http.uri` | | `http://host:port/acp` |
| `acp.client.transport.http.headers.*` | | headers sent on every request, such as an API key; keys keep their case |
| `acp.client.capabilities.read-text-file`, `write-text-file`, `terminal`, `elicitation-form`, `elicitation-url`, `boolean-config-options` | `false` | advertise one only together with its handler, registered in a customizer |

## Dependencies

The Micronaut modules import the Micronaut 4.10 platform BOM. The SDK's Reactor, Jackson
and JUnit versions take precedence over it. The JSON wire format is the SDK's own Jackson mapper,
not Micronaut Serialization.

## Sample

`acp-micronaut-sample` is a runnable agent built on this module. Its tests start it as a process
over stdio and HTTP. In `integration-testing/`, the `micronaut-typescript-*` scenarios run it
against the TypeScript SDK's client.
