/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.quarkus.deployment;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The security adapter's beans are added only with Quarkus security, and they name a class that
 * exists. The tests of this module all run with Quarkus security on the classpath; this one also
 * builds without it, as {@code acp-quarkus-integration-tests} runs.
 */
class SecurityBeansTest {

	@Test
	void theSecurityBeansAreAddedOnlyWithQuarkusSecurity() throws Exception {
		List<AdditionalBeanBuildItem> with = new ArrayList<>();
		new AcpProcessor().securityBeans(new Capabilities(Set.of(Capability.SECURITY)), with::add);
		assertThat(with).singleElement()
			.satisfies(item -> assertThat(item.getBeanClasses()).containsExactly(AcpProcessor.SECURITY_PRODUCERS));
		assertThat(Class.forName(AcpProcessor.SECURITY_PRODUCERS, false, getClass().getClassLoader())).isNotNull();

		List<AdditionalBeanBuildItem> without = new ArrayList<>();
		new AcpProcessor().securityBeans(new Capabilities(Set.of()), without::add);
		assertThat(without).isEmpty();
	}

}
