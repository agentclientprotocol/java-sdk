/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.integration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.agent.transport.InMemoryTransportPair;
import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityCapture;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.identity.AcpIdentityScope;
import com.agentclientprotocol.sdk.identity.AcpSessionAccess;
import com.agentclientprotocol.sdk.identity.Attributed;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpError;
import com.agentclientprotocol.sdk.spec.AcpReply;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The signed-in user reaches an in-process agent's handlers per message, though one client
 * connection serves every user: the client captures the user from the sending thread's security
 * context (here a thread-local stands in for a framework's), the in-memory transport carries the
 * identity beside the message, and the agent restores it into its own security context (another
 * thread-local) on the handler's thread for the length of the handler. A permission answer carries
 * the identity of whoever completed it; sessions belong to their creator.
 */
class InProcessIdentityTest {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private static final AcpIdentity BOB = new AcpIdentity("bob", "https://idp.example", List.of("ROLE_ADJUSTER"),
			null);

	private static final AcpIdentity ALICE = new AcpIdentity("alice", "https://idp.example",
			List.of("ROLE_SUPERVISOR"), null);

	private static final AcpIdentity CAROL = AcpIdentity.of("carol");

	/** The client application's security context: who the current web request is for. */
	private static final ThreadLocal<AcpIdentity> SIGNED_IN = new ThreadLocal<>();

	/** The agent's security context, as a framework adapter's scope fills it. */
	private static final ThreadLocal<AcpIdentity> AGENT_SECURITY = new ThreadLocal<>();

	private static final AcpIdentityCapture CAPTURE = SIGNED_IN::get;

	/** Puts the identity into AGENT_SECURITY and restores what was there on close. */
	private static final AcpIdentityScope SCOPE = identity -> {
		AcpIdentity previous = AGENT_SECURITY.get();
		AGENT_SECURITY.set(identity);
		return () -> AGENT_SECURITY.set(previous);
	};

	private final InMemoryTransportPair pair = InMemoryTransportPair.create();

	private final ExecutorService users = Executors.newFixedThreadPool(8);

	private final ExecutorService handlerThreads = Executors.newFixedThreadPool(2);

	@AfterEach
	void close() throws InterruptedException {
		pair.closeGracefully().block(TIMEOUT);
		users.shutdownNow();
		handlerThreads.shutdownNow();
		users.awaitTermination(5, TimeUnit.SECONDS);
	}

	private AcpSyncClient client(AcpClient.SyncSpec spec) {
		AcpSyncClient client = spec.requestTimeout(TIMEOUT).identityCapture(CAPTURE).build();
		client.initialize();
		return client;
	}

	private AcpSyncClient client() {
		return client(AcpClient.sync(pair.clientTransport()));
	}

	private AcpSyncAgent agent(AcpAgent.SyncAgentBuilder builder) {
		AcpSyncAgent agent = builder.requestTimeout(TIMEOUT)
			.identityScope(SCOPE)
			.newSessionHandler(request -> new AcpSchema.NewSessionResponse(
					"session-" + java.util.UUID.randomUUID(), null, null))
			.build();
		agent.start();
		return agent;
	}

	private static <T> T as(AcpIdentity identity, java.util.concurrent.Callable<T> call) throws Exception {
		SIGNED_IN.set(identity);
		try {
			return call.call();
		}
		finally {
			SIGNED_IN.remove();
		}
	}

	private static PromptRequest prompt(String sessionId) {
		return new PromptRequest(sessionId, List.of(new TextContent("hi")));
	}

	@Test
	void theUserOfTheSendingThreadReachesTheHandlerAndItsSecurityContextOnlyForTheCall() throws Exception {
		AtomicReference<AcpIdentity> fromContext = new AtomicReference<>();
		AtomicReference<AcpIdentity> inSecurity = new AtomicReference<>();
		AtomicReference<AcpIdentity> current = new AtomicReference<>();
		AtomicReference<AcpCaller> caller = new AtomicReference<>();
		AtomicReference<Thread> handlerThread = new AtomicReference<>();
		agent(AcpAgent.sync(pair.agentTransport()).handlerExecutor(handlerThreads)
			.promptHandler((request, context) -> {
				fromContext.set(context.getIdentity());
				inSecurity.set(AGENT_SECURITY.get());
				current.set(AcpIdentityContext.current());
				caller.set(context.getCaller());
				handlerThread.set(Thread.currentThread());
				return PromptResponse.endTurn();
			}));
		AcpSyncClient client = client();

		String sessionId = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();
		as(BOB, () -> client.prompt(prompt(sessionId)));

		assertThat(fromContext.get()).isEqualTo(BOB);
		assertThat(fromContext.get().authorities()).containsExactly("ROLE_ADJUSTER");
		assertThat(inSecurity.get()).isEqualTo(BOB);
		assertThat(current.get()).isEqualTo(BOB);
		// The derived caller is on the wire: the subject and the issuer, nothing else.
		assertThat(caller.get()).isEqualTo(new AcpCaller("bob", null, Map.of("issuer", "https://idp.example")));
		// After the call the handler thread's security context is what it was: empty.
		assertThat(handlerThreads.submit(AGENT_SECURITY::get).get(5, TimeUnit.SECONDS)).isNull();
		assertThat(handlerThreads.submit(AcpIdentityContext::current).get(5, TimeUnit.SECONDS)).isNull();
	}

	@Test
	void withoutASignedInUserNothingIsCarriedAndNothingChanges() throws Exception {
		AtomicReference<AcpIdentity> fromContext = new AtomicReference<>(BOB);
		AtomicReference<AcpCaller> caller = new AtomicReference<>(new AcpCaller("x"));
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			fromContext.set(context.getIdentity());
			caller.set(context.getCaller());
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client();

		String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId();
		assertThat(client.prompt(prompt(sessionId)).stopReason()).isEqualTo(AcpSchema.StopReason.END_TURN);

		assertThat(fromContext.get()).isNull();
		assertThat(caller.get()).isNull();
	}

	@Test
	void theClientSaysWhoACallSentNowWouldGoAsAndACallForNoOneGoesForNoOne() throws Exception {
		List<String> seen = new CopyOnWriteArrayList<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			AcpIdentity identity = context.getIdentity();
			seen.add((identity != null) ? identity.subject() : "no one");
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client();
		AcpAsyncClient async = client.async();

		assertThat(client.currentIdentity()).isNull();
		assertThat(as(BOB, client::currentIdentity)).isEqualTo(BOB);
		assertThat(as(BOB, async::currentIdentity)).isEqualTo(BOB);
		assertThat(as(BOB, () -> AcpIdentityContext.callAs(ALICE, client::currentIdentity))).isEqualTo(ALICE);
		assertThat(as(BOB, () -> AcpIdentityContext.callAs(null, client::currentIdentity))).isNull();

		// a session with no owner admits anyone; the thread is signed in as Bob, but the first three
		// calls were decided to be for no one
		String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId();
		as(BOB, () -> AcpIdentityContext.callAs(null, () -> client.prompt(prompt(sessionId))));
		as(BOB, () -> AcpIdentityContext.callAs(null,
				() -> async.prompt(prompt(sessionId), new CancellationSignal()).block(TIMEOUT)));
		as(BOB, () -> async.prompt(prompt(sessionId), new CancellationSignal())
			.contextWrite(context -> AcpIdentityContext.put(context, null))
			.block(TIMEOUT));
		as(BOB, () -> client.prompt(prompt(sessionId)));

		assertThat(seen).containsExactly("no one", "no one", "no one", "bob");
	}

	@Test
	void concurrentUsersNeverSeeEachOthersIdentity() throws Exception {
		List<String> mismatches = new CopyOnWriteArrayList<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			String expected = request.prompt().get(0) instanceof TextContent text ? text.text() : "?";
			AcpIdentity identity = context.getIdentity();
			AcpIdentity security = AGENT_SECURITY.get();
			if (identity == null || security == null || !identity.subject().equals(expected)
					|| !security.subject().equals(expected)) {
				mismatches.add(expected + " saw " + identity + " / " + security);
			}
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client();
		int usersCount = 8;
		int prompts = 40;
		List<Future<?>> runs = new ArrayList<>();
		CountDownLatch start = new CountDownLatch(1);
		for (int u = 0; u < usersCount; u++) {
			AcpIdentity user = AcpIdentity.of("user-" + u);
			runs.add(users.submit(() -> {
				start.await();
				String sessionId = as(user,
						() -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId());
				for (int i = 0; i < prompts; i++) {
					as(user, () -> client.prompt(new PromptRequest(sessionId, List.of(new TextContent(user.subject())))));
				}
				return null;
			}));
		}
		start.countDown();
		for (Future<?> run : runs) {
			run.get(60, TimeUnit.SECONDS);
		}

		assertThat(mismatches).isEmpty();
	}

	@Test
	void aPermissionAnswerCarriesWhoeverCompletedItApartFromTheTurnsUser() throws Exception {
		BlockingQueue<AcpReply<RequestPermissionResponse>> parked = new LinkedBlockingQueue<>();
		AtomicReference<Attributed<RequestPermissionResponse>> answer = new AtomicReference<>();
		AtomicReference<AcpIdentity> turn = new AtomicReference<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			turn.set(context.getIdentity());
			answer.set(context.client().requestPermissionAttributed(permission(request.sessionId())));
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client(AcpClient.sync(pair.clientTransport()).requestPermissionHandler(request -> {
			AcpReply<RequestPermissionResponse> reply = AcpReply.create();
			parked.add(reply);
			return reply.await();
		}));
		String sessionId = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();

		CompletableFuture<PromptResponse> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> as(BOB, () -> client.prompt(prompt(sessionId)))), users);
		AcpReply<RequestPermissionResponse> reply = parked.poll(10, TimeUnit.SECONDS);
		assertThat(reply).isNotNull();
		// Alice answers on her own request thread; the client's capture reads her there.
		users.submit(() -> as(ALICE, () -> reply.complete(new RequestPermissionResponse(new PermissionSelected("allow")))))
			.get(5, TimeUnit.SECONDS);
		bobsTurn.get(10, TimeUnit.SECONDS);

		assertThat(turn.get()).isEqualTo(BOB);
		assertThat(answer.get().identity()).isEqualTo(ALICE);
		assertThat(AcpCaller.fromMeta(answer.get().value().meta())).contains(AcpCaller.of(ALICE));
	}

	/**
	 * Alice may answer before the handler waits on its reply: the reply learns the client's
	 * capture when it is created, so her answer is still hers (it was no one's when the capture
	 * was learnt only once the handler waited).
	 */
	@Test
	void anAnswerCompletedBeforeTheHandlerWaitsIsStillAttributed() throws Exception {
		BlockingQueue<AcpReply<RequestPermissionResponse>> parked = new LinkedBlockingQueue<>();
		CountDownLatch answered = new CountDownLatch(1);
		AtomicReference<Attributed<RequestPermissionResponse>> answer = new AtomicReference<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			answer.set(context.client().requestPermissionAttributed(permission(request.sessionId())));
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client(AcpClient.sync(pair.clientTransport()).requestPermissionHandler(request -> {
			AcpReply<RequestPermissionResponse> reply = AcpReply.create();
			parked.add(reply);
			await(answered);
			return reply.await();
		}));
		String sessionId = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();

		CompletableFuture<PromptResponse> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> as(BOB, () -> client.prompt(prompt(sessionId)))), users);
		AcpReply<RequestPermissionResponse> reply = parked.poll(10, TimeUnit.SECONDS);
		assertThat(reply).isNotNull();
		users.submit(() -> as(ALICE, () -> reply.complete(new RequestPermissionResponse(new PermissionSelected("allow")))))
			.get(5, TimeUnit.SECONDS);
		answered.countDown();
		bobsTurn.get(10, TimeUnit.SECONDS);

		assertThat(answer.get().identity()).isEqualTo(ALICE);
	}

	@Test
	void anAsynchronousClientHandlerAttributesItsReplyToo() throws Exception {
		BlockingQueue<AcpReply<RequestPermissionResponse>> parked = new LinkedBlockingQueue<>();
		AtomicReference<Attributed<RequestPermissionResponse>> answer = new AtomicReference<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			answer.set(context.client().requestPermissionAttributed(permission(request.sessionId())));
			return PromptResponse.endTurn();
		}));
		AcpAsyncClient client = AcpClient.async(pair.clientTransport())
			.requestTimeout(TIMEOUT)
			.identityCapture(CAPTURE)
			.requestPermissionHandler(request -> {
				AcpReply<RequestPermissionResponse> reply = AcpReply.create();
				parked.add(reply);
				return reply.asMono();
			})
			.build();
		client.initialize().block(TIMEOUT);
		String sessionId = client.newSession(new AcpSchema.NewSessionRequest("/work", List.of()))
			.contextWrite(AcpIdentityContext.with(BOB))
			.block(TIMEOUT)
			.sessionId();

		CompletableFuture<PromptResponse> bobsTurn = client.prompt(prompt(sessionId))
			.contextWrite(AcpIdentityContext.with(BOB))
			.toFuture();
		AcpReply<RequestPermissionResponse> reply = parked.poll(10, TimeUnit.SECONDS);
		assertThat(reply).isNotNull();
		// Named explicitly; a second completion is refused.
		assertThat(reply.complete(new RequestPermissionResponse(new PermissionSelected("allow")), ALICE)).isTrue();
		assertThat(reply.complete(new RequestPermissionResponse(new PermissionSelected("allow")), CAROL)).isFalse();
		bobsTurn.get(10, TimeUnit.SECONDS);

		assertThat(answer.get().identity()).isEqualTo(ALICE);
	}

	@Test
	void anotherUserCannotUseASessionByItsIdUnderTheDefaultCheck() throws Exception {
		List<String> cancelled = new CopyOnWriteArrayList<>();
		CountDownLatch promptRunning = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		agent(AcpAgent.sync(pair.agentTransport())
			.loadSessionHandler(request -> new AcpSchema.LoadSessionResponse(null))
			.cancelHandler(notification -> cancelled.add(notification.sessionId()))
			.promptHandler((request, context) -> {
				promptRunning.countDown();
				await(release);
				return PromptResponse.endTurn();
			}));
		AcpSyncClient client = client();
		String bobs = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();

		assertThatThrownBy(() -> as(CAROL, () -> client.prompt(prompt(bobs)))).isInstanceOfSatisfying(AcpError.class,
				error -> {
					assertThat(error.getCode()).isEqualTo(AcpErrorCodes.RESOURCE_NOT_FOUND);
					assertThat(error.getError().data()).isEqualTo(Map.of("sessionId", bobs));
				});
		assertThatThrownBy(() -> as(CAROL,
				() -> client.loadSession(new AcpSchema.LoadSessionRequest(bobs, "/work", List.of()))))
			.isInstanceOfSatisfying(AcpError.class,
					error -> assertThat(error.getCode()).isEqualTo(AcpErrorCodes.RESOURCE_NOT_FOUND));
		// Nobody signed in is not bob either.
		assertThatThrownBy(() -> client.prompt(prompt(bobs))).isInstanceOf(AcpError.class);

		CompletableFuture<PromptResponse> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> as(BOB, () -> client.prompt(prompt(bobs)))), users);
		assertThat(promptRunning.await(5, TimeUnit.SECONDS)).isTrue();
		as(CAROL, () -> {
			client.cancel(new AcpSchema.CancelNotification(bobs));
			return null;
		});
		as(BOB, () -> client.loadSession(new AcpSchema.LoadSessionRequest(bobs, "/work", List.of())));
		// Carol's cancel was dropped before any handler: bob's own load went through after it.
		assertThat(cancelled).isEmpty();
		release.countDown();
		assertThat(bobsTurn.get(10, TimeUnit.SECONDS).stopReason()).isEqualTo(AcpSchema.StopReason.END_TURN);
	}

	@Test
	void aMembershipCheckAdmitsTheMembersOfASharedConversation() throws Exception {
		AtomicReference<AcpIdentity> seen = new AtomicReference<>();
		AcpSessionAccess members = (sessionId, method, owner, identity) -> owner == null || owner.equals(identity)
				|| CAROL.equals(identity);
		agent(AcpAgent.sync(pair.agentTransport()).sessionAccess(members).promptHandler((request, context) -> {
			seen.set(context.getIdentity());
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client();
		String bobs = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();

		as(CAROL, () -> client.prompt(prompt(bobs)));

		assertThat(seen.get()).isEqualTo(CAROL);
		assertThatThrownBy(() -> as(ALICE, () -> client.prompt(prompt(bobs)))).isInstanceOf(AcpError.class);
	}

	@Test
	void aSessionListHoldsOnlyTheSessionsTheCallerMayUse() throws Exception {
		List<AcpSchema.SessionInfo> known = new CopyOnWriteArrayList<>();
		known.add(new AcpSchema.SessionInfo("stored-1", "/stored"));
		agent(AcpAgent.sync(pair.agentTransport())
			.listSessionsHandler(request -> new AcpSchema.ListSessionsResponse(List.copyOf(known), "next", null))
			.promptHandler((request, context) -> PromptResponse.endTurn()));
		AcpSyncClient client = client();
		String bobs = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();
		String carols = as(CAROL, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();
		known.add(new AcpSchema.SessionInfo(bobs, "/work"));
		known.add(new AcpSchema.SessionInfo(carols, "/work"));

		AcpSchema.ListSessionsResponse bobsList = as(BOB,
				() -> client.listSessions(new AcpSchema.ListSessionsRequest(null)));
		assertThat(bobsList.sessions()).extracting(AcpSchema.SessionInfo::sessionId).containsExactly("stored-1", bobs);
		assertThat(bobsList.nextCursor()).isEqualTo("next");
		assertThat(as(CAROL, () -> client.listSessions(new AcpSchema.ListSessionsRequest(null))).sessions())
			.extracting(AcpSchema.SessionInfo::sessionId)
			.containsExactly("stored-1", carols);
		// Nobody signed in owns neither; a session nobody owns is everyone's.
		assertThat(client.listSessions(new AcpSchema.ListSessionsRequest(null)).sessions())
			.extracting(AcpSchema.SessionInfo::sessionId)
			.containsExactly("stored-1");
	}

	@Test
	void aMembershipCheckDecidesWhatTheListShowsToo() throws Exception {
		List<String> asked = new CopyOnWriteArrayList<>();
		AcpSessionAccess members = (sessionId, method, owner, identity) -> {
			asked.add(method);
			return owner == null || owner.equals(identity) || CAROL.equals(identity);
		};
		List<AcpSchema.SessionInfo> known = new CopyOnWriteArrayList<>();
		agent(AcpAgent.sync(pair.agentTransport())
			.sessionAccess(members)
			.listSessionsHandler(request -> new AcpSchema.ListSessionsResponse(List.copyOf(known)))
			.promptHandler((request, context) -> PromptResponse.endTurn()));
		AcpSyncClient client = client();
		String bobs = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();
		known.add(new AcpSchema.SessionInfo(bobs, "/work"));

		assertThat(as(CAROL, () -> client.listSessions(new AcpSchema.ListSessionsRequest(null))).sessions())
			.extracting(AcpSchema.SessionInfo::sessionId)
			.containsExactly(bobs);
		assertThat(as(ALICE, () -> client.listSessions(new AcpSchema.ListSessionsRequest(null))).sessions()).isEmpty();
		assertThat(asked).containsOnly(AcpSchema.METHOD_SESSION_LIST);
	}

	@Test
	void aStopSignalCancelsAsThePromptsUserFromAnyThread() throws Exception {
		CountDownLatch promptRunning = new CountDownLatch(1);
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			promptRunning.countDown();
			while (!context.isCancelled()) {
				Thread.onSpinWait();
			}
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = client();
		String bobs = as(BOB, () -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())))
			.sessionId();
		CancellationSignal stop = new CancellationSignal();

		CompletableFuture<PromptResponse> bobsTurn = CompletableFuture
			.supplyAsync(() -> call(() -> as(BOB, () -> client.prompt(prompt(bobs), stop))), users);
		assertThat(promptRunning.await(5, TimeUnit.SECONDS)).isTrue();
		as(CAROL, () -> {
			stop.cancel();
			return null;
		});

		assertThat(bobsTurn.get(10, TimeUnit.SECONDS).stopReason()).isEqualTo(AcpSchema.StopReason.CANCELLED);
	}

	@Test
	void explicitIdentityWithoutAFrameworkReachesTheAgent() throws Exception {
		AtomicReference<AcpIdentity> seen = new AtomicReference<>();
		agent(AcpAgent.sync(pair.agentTransport()).promptHandler((request, context) -> {
			seen.set(context.getIdentity());
			return PromptResponse.endTurn();
		}));
		AcpSyncClient client = AcpClient.sync(pair.clientTransport()).requestTimeout(TIMEOUT).build();
		client.initialize();

		String sessionId = AcpIdentityContext.callAs(BOB,
				() -> client.newSession(new AcpSchema.NewSessionRequest("/work", List.of())).sessionId());
		client.async()
			.prompt(prompt(sessionId))
			.contextWrite(AcpIdentityContext.with(BOB))
			.block(TIMEOUT);

		assertThat(seen.get()).isEqualTo(BOB);
	}

	private static RequestPermissionRequest permission(String sessionId) {
		return new RequestPermissionRequest(sessionId,
				new ToolCallUpdate("call-1", "Approve the payout", ToolKind.EDIT, ToolCallStatus.PENDING),
				List.of(new PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE)));
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(10, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static <T> T call(java.util.concurrent.Callable<T> call) {
		try {
			return call.call();
		}
		catch (RuntimeException e) {
			throw e;
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

}
