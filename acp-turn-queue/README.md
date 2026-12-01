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
  queue starts no thread of its own. When a turn ends, its `response()` completes first, then the
  listener's `turnFinished`, and only then does the next turn start, so turn N's end is always seen
  before turn N+1's start.
- **Each turn is sent as the user who submitted it.** `submit` finds the user on the submitting
  thread, as the client would for a call sent there and then (`client.currentIdentity()`: the
  identity the thread runs for, else what the client's `AcpIdentityCapture` reads, such as Spring's
  `SecurityContextHolder`). The prompt is sent as that user however long it waited, though a waiting
  turn is sent from the thread that delivered the previous answer, whose security context is someone
  else's or no one's. A turn submitted for no one is sent for no one. So with the default
  `AcpSessionAccess.ownerOnly()`, an owner's queued turn is accepted and nobody else's passes as the
  owner. Without a capture, submit as a user with
  `AcpIdentityContext.runAs(identity, () -> turns.submit(request))`.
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
  `cancelled`). `cancelRunning(sessionId)` stops a session's running turn, if it has one, and leaves its
  waiting turns queued to run next, which is what a "Stop" button wants; it returns whether there was a
  running turn. `cancelAll(sessionId)` cancels every turn of a session, and `close()` the whole queue,
  which then refuses new turns. Waiting turns cancelled by `cancelAll` or `close` complete with a
  `CancellationException` before the call returns.
- **For a UI.** `waitingTurns(sessionId)`, `turns(sessionId)` (the running turn, then the waiting
  ones, each with its `caller()` and `state()`), and a `TurnListener` told when a turn starts and
  when it finishes, with the agent's answer or the error. The calls come in order, so a chat can
  show each turn's message when it starts and its end when it finishes, without ordering them
  itself:

```java
AcpTurnQueue turns = AcpTurnQueue.builder(client)
    .maxWaitingTurns(8)
    .listener(new TurnListener() {
        @Override
        public void turnStarted(QueuedTurn turn) {
            ui.showRunning(turn.sessionId(), turn.caller(), turns.waitingTurns(turn.sessionId()));
        }

        @Override
        public void turnFinished(QueuedTurn turn, PromptResponse response, Throwable error) {
            if (response != null) {
                ui.showDone(turn.sessionId(), response.stopReason());
            }
            else if (turn.request().isPresent()) {      // it was sent, and failed
                ui.showFailed(turn.sessionId(), error.getMessage());
            }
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
