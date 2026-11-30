/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.agentclientprotocol.sdk.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * The person (or service) on whose behalf a client sends one request or response: an SDK
 * convention carried in the message's {@code _meta}, under {@value #META_KEY}. Use it when several
 * people share one ACP connection or session, as in an application that runs its agent in process
 * and lets each of its users prompt the same session, and the agent needs to know who sent a
 * prompt or who answered a permission request. The wire format beyond {@code _meta} does not
 * change, so a peer that does not know the convention ignores it.
 *
 * <p>On the wire it is one object under the key: {@code {"id":"bob","name":"Bob",
 * "attributes":{"role":"adjuster"}}}, with {@code name} left out when null and {@code attributes}
 * when empty. ACP reserves only the W3C trace-context keys at the root of {@code _meta} and
 * recommends domain-prefixed keys for custom data, hence the key's prefix.
 *
 * <p><b>Client.</b> Attach the caller to the requests a person sends, such as
 * {@code session/new} and {@code session/prompt}, and to the {@code RequestPermissionResponse} of the
 * person who answered a permission request:
 * <pre>{@code
 * AcpCaller bob = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));
 * client.prompt(new PromptRequest(sessionId, prompt, bob.addToMeta(null)));
 *
 * AcpCaller alice = new AcpCaller("alice", "Alice", Map.of("role", "supervisor"));
 * return new RequestPermissionResponse(new PermissionSelected("allow"), alice.addToMeta(null));
 * }</pre>
 *
 * <p><b>Agent.</b> Read it with {@link #fromMeta(Map)} from a request's or response's
 * {@code _meta}: {@code AcpCaller.fromMeta(promptRequest.meta())} is the person who sent the turn,
 * and {@link #fromMeta(Map) AcpCaller.fromMeta(permissionResponse.meta())} the person who answered a
 * permission request, which may be someone else; the SDK never fills one from the other. An
 * annotated agent's handler method can take an {@code AcpCaller} parameter instead (null when the
 * request carries none). During a prompt turn, the permission and elicitation requests an agent
 * sends through its {@code PromptContext} or {@code SyncPromptContext} carry the turn's caller,
 * unless the agent set one in that request's {@code _meta} itself, so the client can show whose
 * turn asks.
 *
 * <p><b>Trust.</b> The caller is what the client declares, trusted exactly as much as the client
 * is. It is not authentication: over HTTP, the user the host authenticated is the connection's
 * {@code java.security.Principal} ({@code AcpAgentTransport.principal()}), a separate value the SDK
 * does not reconcile with this one. In process, the application is the client, and supplying the
 * caller in {@code _meta} is the supported way to tell the agent who acts.
 *
 * @param id the caller's id, such as a user name; not blank
 * @param name a display name, or null for none
 * @param attributes application data about the caller, such as a role; never null, immutable,
 * empty when there is none, in the order given
 * @author Mark Pollack
 * @since 0.83.0
 */
public record AcpCaller(String id, @Nullable String name, Map<String, Object> attributes) {

	/** The {@code _meta} key the caller travels under: {@value}. */
	public static final String META_KEY = "agentclientprotocol.com/java-sdk/caller";

	/**
	 * Creates a caller; {@code attributes} is copied.
	 * @param id the caller's id; not blank
	 * @param name a display name, or null for none
	 * @param attributes application data about the caller; its keys and values must not be null
	 * @throws IllegalArgumentException if {@code id} is blank, or {@code attributes} is null or
	 * holds a null key or value
	 */
	public AcpCaller {
		Assert.hasText(id, "The caller id must not be blank");
		Assert.notNull(attributes, "The attributes must not be null");
		Map<String, Object> copy = new LinkedHashMap<>();
		attributes.forEach((key, value) -> {
			Assert.notNull(key, "An attribute name must not be null");
			Assert.notNull(value, "The value of attribute '" + key + "' must not be null");
			copy.put(key, value);
		});
		attributes = Collections.unmodifiableMap(copy);
	}

	/**
	 * Creates a caller with only an id.
	 * @param id the caller's id; not blank
	 */
	public AcpCaller(String id) {
		this(id, null, Map.of());
	}

	/**
	 * Creates a caller with an id and a display name, and no attributes.
	 * @param id the caller's id; not blank
	 * @param name a display name, or null for none
	 */
	public AcpCaller(String id, @Nullable String name) {
		this(id, name, Map.of());
	}

	/**
	 * Reads the caller from a request's or response's {@code _meta}. Reading is lenient, so that
	 * a malformed value from a peer never fails the message it came with: no {@code _meta}, no
	 * {@value #META_KEY} entry, an entry that is not an object, or one whose {@code id} is not a
	 * non-blank string, each give empty. A {@code name} that is not a string is read as none, an
	 * {@code attributes} that is not an object as none, and attribute entries whose value is null
	 * are skipped. An {@code AcpCaller} put into the map directly, as an in-process client may, is
	 * returned as it is.
	 * @param meta the {@code _meta} map, as the JSON mapper read it (nested objects are maps), or
	 * null
	 * @return the caller, or empty when there is none or it is malformed
	 */
	public static Optional<AcpCaller> fromMeta(@Nullable Map<String, ?> meta) {
		if (meta == null) {
			return Optional.empty();
		}
		Object value = meta.get(META_KEY);
		if (value instanceof AcpCaller caller) {
			return Optional.of(caller);
		}
		if (!(value instanceof Map<?, ?> object) || !(object.get("id") instanceof String id) || id.isBlank()) {
			return Optional.empty();
		}
		String name = (object.get("name") instanceof String text) ? text : null;
		Map<String, Object> attributes = new LinkedHashMap<>();
		if (object.get("attributes") instanceof Map<?, ?> entries) {
			entries.forEach((key, attribute) -> {
				if (key != null && attribute != null) {
					attributes.put(key.toString(), attribute);
				}
			});
		}
		return Optional.of(new AcpCaller(id, name, attributes));
	}

	/**
	 * Returns a new {@code _meta} map: the entries of {@code meta}, in their order, and this caller
	 * under {@value #META_KEY}, replacing a caller {@code meta} already holds. {@code meta} is not
	 * changed. Pass the result as the {@code _meta} of the request or response to send.
	 * @param meta the {@code _meta} to add to, or null for none
	 * @return a new, unmodifiable map holding this caller as {@link #toMap()}
	 */
	public Map<String, Object> addToMeta(@Nullable Map<String, ?> meta) {
		Map<String, Object> result = new LinkedHashMap<>();
		if (meta != null) {
			result.putAll(meta);
		}
		result.put(META_KEY, toMap());
		return Collections.unmodifiableMap(result);
	}

	/**
	 * Returns this caller as the JSON object it is written as: {@code id}, then {@code name} unless
	 * null, then {@code attributes} unless empty.
	 * @return a new, unmodifiable map
	 */
	public Map<String, Object> toMap() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("id", id);
		if (name != null) {
			map.put("name", name);
		}
		if (!attributes.isEmpty()) {
			map.put("attributes", attributes);
		}
		return Collections.unmodifiableMap(map);
	}

}
