/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.spec;

import java.util.List;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.agentclientprotocol.sdk.spec.UnhandledNotifications.Report;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A protocol notification without a handler is logged at WARN once per method and session, then
 * at DEBUG; the remembered methods are bounded, and an extension notification is DEBUG only.
 */
class UnhandledNotificationsTest {

	@Test
	void eachMethodIsWarnedOnceThenDebug() {
		UnhandledNotifications unhandled = new UnhandledNotifications();
		assertThat(unhandled.report("auth/status_update")).isEqualTo(Report.FIRST);
		assertThat(unhandled.report("auth/status_update")).isEqualTo(Report.DEBUG);
		assertThat(unhandled.report("auth/status_update")).isEqualTo(Report.DEBUG);
		assertThat(unhandled.report("session/other")).isEqualTo(Report.FIRST);
	}

	@Test
	void eachSessionWarnsOnItsOwn() {
		assertThat(new UnhandledNotifications().report("auth/status_update")).isEqualTo(Report.FIRST);
		assertThat(new UnhandledNotifications().report("auth/status_update")).isEqualTo(Report.FIRST);
	}

	@Test
	void pastTheLimitOneMoreWarnSaysSoAndTheRestAreDebug() {
		UnhandledNotifications unhandled = new UnhandledNotifications();
		for (int i = 0; i < UnhandledNotifications.MAX_METHODS; i++) {
			assertThat(unhandled.report("m/" + i)).isEqualTo(Report.FIRST);
		}
		assertThat(unhandled.report("m/limit")).isEqualTo(Report.FIRST_PAST_LIMIT);
		assertThat(unhandled.report("m/limit")).isEqualTo(Report.DEBUG);
		assertThat(unhandled.report("m/later")).isEqualTo(Report.DEBUG);
		// A method remembered before the limit is still a repeat.
		assertThat(unhandled.report("m/0")).isEqualTo(Report.DEBUG);
	}

	@Test
	void theLogLevelsFollowTheReport() {
		Logger logger = (Logger) LoggerFactory.getLogger(UnhandledNotificationsTest.class);
		Level previous = logger.getLevel();
		logger.setLevel(Level.DEBUG);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			UnhandledNotifications unhandled = new UnhandledNotifications();
			unhandled.log(logger, "_auth/status_update");
			for (int i = 0; i < 3; i++) {
				unhandled.log(logger, "auth/status_update");
			}
			for (int i = 1; i < UnhandledNotifications.MAX_METHODS; i++) {
				unhandled.log(logger, "m/" + i);
			}
			unhandled.log(logger, "m/limit");
			unhandled.log(logger, "m/later");

			List<ILoggingEvent> events = appender.list;
			assertThat(events.get(0).getLevel()).isEqualTo(Level.DEBUG);
			assertThat(events.get(0).getFormattedMessage()).contains("extension notification", "_auth/status_update");
			assertThat(events.subList(1, 4)).extracting(ILoggingEvent::getLevel)
				.containsExactly(Level.WARN, Level.DEBUG, Level.DEBUG);
			assertThat(events.get(1).getFormattedMessage()).contains("auth/status_update", "once per method");
			ILoggingEvent limit = events.get(events.size() - 2);
			assertThat(limit.getLevel()).isEqualTo(Level.WARN);
			assertThat(limit.getFormattedMessage()).contains("m/limit", "DEBUG only");
			assertThat(events.get(events.size() - 1).getLevel()).isEqualTo(Level.DEBUG);
			assertThat(events).filteredOn(event -> event.getLevel() == Level.WARN)
				.hasSize(UnhandledNotifications.MAX_METHODS + 1);
		}
		finally {
			logger.detachAppender(appender);
			logger.setLevel(previous);
		}
	}

}
