/*
 * Copyright 2025-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.transport;

import java.net.http.HttpRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.util.Assert;

/**
 * The headers an application adds to a remote client transport's requests, by name: a fixed
 * value, or a supplier read each time a request (or handshake) is built, for a token that
 * changes. A name is checked when it is added, so a header the transport sets itself, or one the
 * JDK refuses to send, fails at configuration time instead of on the first request. Header names
 * are case-insensitive: adding a name again replaces its value. Safe to read while another thread
 * adds; meant to be configured before the transport connects.
 */
final class ClientHeaders {

	private record Header(String name, Supplier<String> value) {
	}

	/** Lower-cased names the transport sets itself. */
	private final Predicate<String> ownedByTransport;

	/** Keyed by lower-cased name, in the order the names were first added; replaced, never changed. */
	private volatile Map<String, Header> headers = Map.of();

	/**
	 * Creates an empty set of headers.
	 * @param ownedByTransport whether a lower-cased header name is one the transport sets itself
	 */
	ClientHeaders(Predicate<String> ownedByTransport) {
		this.ownedByTransport = ownedByTransport;
	}

	/**
	 * Adds a header with a fixed value, replacing any value set for the same name.
	 * @throws IllegalArgumentException if the name or value is null or not a valid header, or the
	 * transport or the JDK owns the name
	 */
	void put(String name, String value) {
		Assert.notNull(value, "The value of header " + name + " can not be null");
		check(name, value);
		store(name, () -> value);
	}

	/**
	 * Adds a header whose value is read from {@code value} for each request, replacing any value
	 * set for the same name.
	 * @throws IllegalArgumentException if the name is null or not a valid header name, the
	 * transport or the JDK owns it, or {@code value} is null
	 */
	void put(String name, Supplier<String> value) {
		Assert.notNull(value, "The value supplier of header " + name + " can not be null");
		check(name, "x");
		store(name, value);
	}

	/**
	 * Adds each header of {@code values}, as {@link #put(String, String)} does.
	 * @throws IllegalArgumentException if {@code values} is null, or as {@code put} does
	 */
	void putAll(Map<String, String> values) {
		Assert.notNull(values, "The headers can not be null");
		values.forEach(this::put);
	}

	/**
	 * Hands each header's current value to {@code setter}, in the order the names were added.
	 * @throws IllegalStateException if a supplier returns null; whatever a supplier throws
	 */
	void applyTo(BiConsumer<String, String> setter) {
		for (Header header : headers.values()) {
			String value = header.value().get();
			if (value == null) {
				throw new IllegalStateException("The value supplier of header " + header.name() + " returned null");
			}
			setter.accept(header.name(), value);
		}
	}

	private void check(String name, String sample) {
		Assert.hasText(name, "The header name can not be empty");
		Assert.isTrue(!ownedByTransport.test(name.toLowerCase(Locale.ROOT)),
				"The transport sets the " + name + " header itself");
		try {
			// The JDK's own check: a malformed name or value, or a restricted header such as
			// Host or Connection (unless jdk.httpclient.allowRestrictedHeaders allows it).
			HttpRequest.newBuilder().header(name, sample);
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("Header " + name + " can not be sent: " + ex.getMessage(), ex);
		}
	}

	private synchronized void store(String name, Supplier<String> value) {
		Map<String, Header> copy = new LinkedHashMap<>(headers);
		copy.put(name.toLowerCase(Locale.ROOT), new Header(name, value));
		headers = Collections.unmodifiableMap(copy);
	}

}
