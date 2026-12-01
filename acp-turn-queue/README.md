# ACP Turn Queue

`acp-turn-queue` lets several people prompt one ACP session through one client. A prompt sent while
the session is busy waits for the turn before it, instead of being refused. Each prompt keeps its
own sender.

ACP allows one prompt at a time per session, and the SDK's agents enforce it: a second
`session/prompt` on a busy session is refused with `-32600`. An application that shares one session
between several users, such as a chat that runs its agent in process, needs those prompts to queue.
The queue is above the protocol and is not part of the ACP specification: the agent still sees one
prompt at a time, as ACP requires.

```xml
<dependency>
    <groupId>com.agentclientprotocol</groupId>
    <artifactId>acp-turn-queue</artifactId>
</dependency>
```

It depends on `acp-core` only, and works with any client and any transport.

## Use

```java
AcpTurnQueue turns = AcpTurnQueue.create(client);   // an AcpSyncClient or an AcpAsyncClient

AcpCaller bob = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));
AcpCaller alice = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));

QueuedTurn bobs = turns.submit(new PromptRequest(sessionId, prompt, bob.addToMeta(null)));
QueuedTurn alices = turns.submit(new PromptRequest(sessionId, other, alice.addToMeta(null)));

PromptResponse answer = alices.response().join();   // sent once the agent has answered Bob
```

- **Order.** A session's turns run one at a time, in the order they were submitted; the next is sent
  when the agent has answered the one before. Different sessions do not wait for each other. The
  queue starts no thread of its own.
- **Each turn keeps its caller.** A turn is sent as the very `PromptRequest` that was submitted (or
  that its supplier built), `_meta` included, so the agent reads each turn's own `AcpCaller` however
  long it waited.
- **A request built when its turn starts.** When a prompt should reflect what happened while it
  waited, such as what people said since the agent's last turn, submit a supplier instead of a
  request. The queue calls it once, when the turn starts, and sends what it returns:

  ```java
  QueuedTurn turn = turns.submit(sessionId, alice,            // alice: for display while waiting
      () -> new PromptRequest(sessionId, promptWith(saidSinceLastTurn()), alice.addToMeta(null)));
  ```

  Until the turn starts, `turn.request()` is empty; from then on it holds the built request.
  `turn.caller()` is the caller given to `submit`, for display. The caller the agent sees is the one
  the built request carries in its `_meta`; the queue never adds or changes it. The supplier runs
  outside the queue's lock on the thread that starts the turn (the submitter's when the session is
  idle, otherwise the one that delivered the previous answer), so it must be quick and must not
  block. If it throws, returns null, or builds a request for another session, that turn fails,
  nothing is sent, and the next turn starts. A turn cancelled before it starts is never built.
- **Bound.** At most `maxWaitingTurns` (32 by default) wait per session, besides the running turn;
  `submit` refuses one more with `TurnQueueFullException`, before anything is sent.
- **Cancel.** `turn.cancel()` takes a waiting turn out without sending anything; on the running turn
  it sends `session/cancel`, and the turn ends with the agent's answer (normally stop reason
  `cancelled`). `cancelAll(sessionId)` does this for every turn of a session, and `close()` for the
  whole queue, which then refuses new turns. Waiting turns cancelled by either complete with a
  `CancellationException` before the call returns.
- **For a UI.** `waitingTurns(sessionId)`, `turns(sessionId)` (the running turn, then the waiting
  ones, each with its `caller()` and `state()`), and a `TurnListener` told when a turn starts and
  when it finishes:

```java
AcpTurnQueue turns = AcpTurnQueue.builder(client)
    .maxWaitingTurns(8)
    .listener(new TurnListener() {
        @Override
        public void turnStarted(QueuedTurn turn) {
            ui.showRunning(turn.sessionId(), turn.caller(), turns.waitingTurns(turn.sessionId()));
        }
    })
    .build();
```

A turn's `response()` completes on the thread that delivered the agent's answer: chain blocking
work with the `*Async` methods of `CompletableFuture`. Listener methods must not block.

**Limits.** The queue knows only the turns submitted to it; a prompt sent on the same session
directly through the client still collides with a queued one. A prompt that fails on the client
while the agent may still be working, as when the client's `promptTimeout` passes, ends its turn,
and the agent may refuse the next. The queue does not own the client: closing one does not close the
other.

## With Spring Boot, Micronaut or Quarkus

The integrations do not create a queue: an application that wants one declares it over the client
bean the integration provides, as a singleton closed with the application.

Spring Boot (`close()` is called on shutdown, as for any `AutoCloseable` bean):

```java
@Bean
AcpTurnQueue acpTurnQueue(AcpSyncClient client) {
    return AcpTurnQueue.create(client);
}
```

Micronaut:

```java
@Factory
class TurnQueueFactory {

    @Singleton
    @Bean(preDestroy = "close")
    AcpTurnQueue acpTurnQueue(AcpSyncClient client) {
        return AcpTurnQueue.create(client);
    }

}
```

Quarkus:

```java
@ApplicationScoped
class TurnQueueProducer {

    @Produces
    @Singleton
    AcpTurnQueue acpTurnQueue(AcpSyncClient client) {
        return AcpTurnQueue.create(client);
    }

    void close(@Disposes AcpTurnQueue queue) {
        queue.close();
    }

}
```
