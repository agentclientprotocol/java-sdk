/*
 * Copyright 2026-2026 the original author or authors.
 */

package com.agentclientprotocol.sdk.client.queue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.jar.JarFile;

import com.agentclientprotocol.sdk.client.AcpAsyncClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.CancellationSignal;
import com.agentclientprotocol.sdk.identity.AcpIdentity;
import com.agentclientprotocol.sdk.identity.AcpIdentityContext;
import com.agentclientprotocol.sdk.spec.AcpCaller;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.util.Assert;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.LocationProvider;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * acp-turn-queue: a client-side queue over acp-core's client. It may use the client it queues for
 * (the async and sync clients and the cancellation signal), the schema's prompt types and the
 * caller convention, the identity value and the context it sends a turn as its submitter with,
 * and acp-core's argument checks; nothing else of the SDK (no agent, session, transport, JSON,
 * capability or other identity code), and of Reactor only {@code Mono}, which the client returns.
 * Its public API is plain Java: no Reactor type appears in it.
 */
@AnalyzeClasses(locations = TurnQueueArchitectureTest.ThisModule.class,
		importOptions = ImportOption.DoNotIncludeTests.class)
class TurnQueueArchitectureTest {

	@ArchTest
	static void importsThisModuleAndNothingElse(JavaClasses classes) {
		assertThat(classes.contain(ThisModule.ANCHOR)).as("this module's classes are imported").isTrue();
		assertThat(classes).allMatch(ThisModule::isFromThisModule, "comes from this module's main classes");
	}

	/** What the queue may use of acp-core. */
	static final DescribedPredicate<JavaClass> CLIENT_API = belongToAnyOf(AcpAsyncClient.class, AcpSyncClient.class,
			CancellationSignal.class, AcpSchema.class, AcpCaller.class, AcpIdentity.class, AcpIdentityContext.class,
			Assert.class)
		.as("the client, the schema, the caller convention, the identity and its context, and Assert");

	@ArchTest
	static final ArchRule usesOnlyTheClientApi = noClasses().should()
		.dependOnClassesThat(resideInAPackage("com.agentclientprotocol.sdk..")
			.and(not(ThisModule.classes()))
			.and(not(CLIENT_API))
			.as("SDK classes other than the client API"))
		.because("the queue sits above the client and must work with any transport");

	@ArchTest
	static final ArchRule usesNoFrameworkAndOnlyMonoOfReactor = noClasses().should()
		.dependOnClassesThat(resideInAnyPackage("reactor..", "org.springframework..", "io.micronaut..", "io.quarkus..",
				"jakarta..")
			.and(not(belongToAnyOf(reactor.core.publisher.Mono.class)))
			.as("framework classes, or Reactor beyond Mono"))
		.because("the module is for every framework and exposes plain Java futures");

	@ArchTest
	static final ArchRule publicMethodsReturnNoReactorType = methods().that()
		.arePublic()
		.and()
		.areDeclaredInClassesThat()
		.arePublic()
		.should()
		.notHaveRawReturnType(resideInAPackage("reactor.."))
		.because("callers get CompletableFuture, whatever client they queue for");

	/**
	 * Imports the directory or jar holding this module's main classes, found from {@code ANCHOR}, so
	 * the rules never see a dependency's classes or the tests.
	 */
	public static final class ThisModule implements LocationProvider {

		static final Class<?> ANCHOR = AcpTurnQueue.class;

		@Override
		public Set<Location> get(Class<?> testClass) {
			Path root = root();
			try {
				return Set.of(Files.isDirectory(root) ? Location.of(root) : Location.of(new JarFile(root.toFile())));
			}
			catch (IOException ex) {
				throw new UncheckedIOException(ex);
			}
		}

		static boolean isFromThisModule(JavaClass javaClass) {
			String root = root().toUri().getPath();
			return javaClass.getBaseComponentType()
				.getSource()
				.map(source -> source.getUri().toString().contains(root))
				.orElse(false);
		}

		static DescribedPredicate<JavaClass> classes() {
			return DescribedPredicate.describe("classes of this module", ThisModule::isFromThisModule);
		}

		private static Path root() {
			try {
				return Path.of(ANCHOR.getProtectionDomain().getCodeSource().getLocation().toURI());
			}
			catch (URISyntaxException ex) {
				throw new IllegalStateException(ex);
			}
		}

	}

}
