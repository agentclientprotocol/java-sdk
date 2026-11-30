/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spec;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.json.AcpJsonMapper;
import com.agentclientprotocol.sdk.json.TypeRef;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The caller convention: an {@link AcpCaller} travels in {@code _meta} under one namespaced key, as
 * an exact JSON object, and reads back from what a JSON mapper produced; reading is lenient.
 */
class AcpCallerTest {

	private final AcpJsonMapper mapper = AcpJsonMapper.createDefault();

	private static final AcpCaller BOB = new AcpCaller("bob", "Bob", Map.of("role", "adjuster"));

	@Test
	void theCallerIsWrittenUnderItsKeyAsAnExactObject() throws IOException {
		var request = new AcpSchema.PromptRequest("s1", List.of(new AcpSchema.TextContent("hi")), BOB.addToMeta(null));

		assertThat(mapper.writeValueAsString(request)).isEqualTo("{\"sessionId\":\"s1\","
				+ "\"prompt\":[{\"type\":\"text\",\"text\":\"hi\"}],"
				+ "\"_meta\":{\"agentclientprotocol.com/java-sdk/caller\":"
				+ "{\"id\":\"bob\",\"name\":\"Bob\",\"attributes\":{\"role\":\"adjuster\"}}}}");
	}

	@Test
	void aNullNameAndEmptyAttributesAreLeftOut() throws IOException {
		var response = new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionSelected("allow"),
				new AcpCaller("alice").addToMeta(null));

		assertThat(mapper.writeValueAsString(response))
			.isEqualTo("{\"outcome\":{\"outcome\":\"selected\",\"optionId\":\"allow\"},"
					+ "\"_meta\":{\"agentclientprotocol.com/java-sdk/caller\":{\"id\":\"alice\"}}}");
	}

	@Test
	void theCallerRoundTripsThroughJson() throws IOException {
		var request = new AcpSchema.NewSessionRequest("/w", List.of(), null, BOB.addToMeta(Map.of("traceparent", "00-x")));
		String json = mapper.writeValueAsString(request);

		AcpSchema.NewSessionRequest read = mapper.readValue(json, new TypeRef<AcpSchema.NewSessionRequest>() {
		});

		assertThat(AcpCaller.fromMeta(read.meta())).contains(BOB);
		assertThat(read.meta()).containsEntry("traceparent", "00-x");
		assertThat(mapper.writeValueAsString(read)).isEqualTo(json);
	}

	@Test
	void addingCopiesTheMetaInItsOrderAndLeavesItUnchanged() {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("traceparent", "00-x");
		meta.put(AcpCaller.META_KEY, Map.of("id", "someone-else"));

		Map<String, Object> added = BOB.addToMeta(meta);

		assertThat(meta).containsEntry(AcpCaller.META_KEY, Map.of("id", "someone-else"));
		assertThat(added.keySet()).containsExactly("traceparent", AcpCaller.META_KEY);
		assertThat(added.get(AcpCaller.META_KEY)).isEqualTo(BOB.toMap());
		assertThatThrownBy(() -> added.put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
	}

	@Test
	void readingIsLenient() {
		assertThat(AcpCaller.fromMeta(null)).isEmpty();
		assertThat(AcpCaller.fromMeta(Map.of())).isEmpty();
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, "bob"))).isEmpty();
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, Map.of("name", "Bob")))).isEmpty();
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, Map.of("id", 7)))).isEmpty();
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, Map.of("id", " ")))).isEmpty();

		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, Map.of("id", "bob", "name", 7, "attributes", "x"))))
			.contains(new AcpCaller("bob"));
		Map<Object, Object> attributes = new HashMap<>();
		attributes.put("role", "adjuster");
		attributes.put("team", null);
		attributes.put(null, "dropped");
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, Map.of("id", "bob", "attributes", attributes))))
			.contains(new AcpCaller("bob", null, Map.of("role", "adjuster")));
	}

	@Test
	void aCallerPutIntoTheMetaDirectlyIsReadAsItIs() {
		assertThat(AcpCaller.fromMeta(Map.of(AcpCaller.META_KEY, BOB))).containsSame(BOB);
	}

	@Test
	void aCallerNeedsAnIdAndKeepsItsAttributesImmutable() {
		assertThatThrownBy(() -> new AcpCaller(" ")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AcpCaller("bob", null, null)).isInstanceOf(IllegalArgumentException.class);
		Map<String, Object> withNull = new HashMap<>();
		withNull.put("role", null);
		assertThatThrownBy(() -> new AcpCaller("bob", null, withNull)).isInstanceOf(IllegalArgumentException.class);

		Map<String, Object> attributes = new LinkedHashMap<>();
		attributes.put("role", "adjuster");
		AcpCaller caller = new AcpCaller("bob", "Bob", attributes);
		attributes.put("role", "changed");
		assertThat(caller.attributes()).containsExactly(Map.entry("role", "adjuster"));
		assertThatThrownBy(() -> caller.attributes().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
		assertThat(new AcpCaller("bob", "Bob").attributes()).isEmpty();
	}

}
