# acp-core

Core implementation of the Agent Client Protocol for Java. Provides client and agent APIs, protocol types, stdio transport, and Project Reactor-based async support.

## Key Classes

| Class | Purpose |
|-------|---------|
| `AcpClient` | Factory — `AcpClient.sync()` and `AcpClient.async()` |
| `AcpAgent` | Factory — `AcpAgent.sync()` and `AcpAgent.async()` |
| `AcpSchema` | All protocol types (requests, responses, updates) |
| `StdioAcpClientTransport` | Launches agent as subprocess, communicates over stdin/stdout |
| `StdioAcpAgentTransport` | Reads from stdin, writes to stdout |
| `InMemoryTransportPair` | An agent and the application's own client in one JVM |
| `AcpIdentity` | The signed-in user a message is for, carried beside it inside the JVM, never on the wire |
| `AcpIdentityCapture` / `AcpIdentityScope` | A framework adapter's two sides: read the user when the client sends; put it into the framework's security context while the agent's handler runs |
| `AcpSessionAccess` | Who may act on a session (default: its creator) |
| `AcpReply` | A permission or elicitation answer completed later, by whoever answers, attributed to them |
| `AcpCaller` | Who a request is for, as the client declares it in `_meta` |
| `AcpForwarder` | An agent that is the client of another agent forwards its turns, and its user's caller |

## Installation

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-core</artifactId>
    <version>${acp.version}</version>
</dependency>
```

## Documentation

- [API Reference](https://lab.pollack.ai/docs/acp-java-sdk/reference/java)
- [Tutorial](https://lab.pollack.ai/docs/acp-java-sdk/tutorial)
