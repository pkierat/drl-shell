package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.builder.ReleaseId;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.fixtures.CompiledClasses;

/**
 * Pins what a classloader handed to the <em>builder</em> buys, and what an appended classpath entry
 * can cost.
 *
 * <p>Asserts Drools' behavior, not this project's - like every other test in this package, it is
 * written against raw {@code KieServices} and is the regression suite for the next engine upgrade.
 * When one of these fails, the engine has changed and the classloader design needs revisiting; do
 * not adjust the assertion to make it pass.
 *
 * <p>Every class these tests resolve is compiled at test time into a temporary directory ({@link
 * CompiledClasses}). A fixture class under {@code src/test/java} would already be visible to the
 * parent classloader, and would resolve identically with or without the classloader argument - the
 * test would assert nothing.
 */
class SessionClasspathContractTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private static final String ORDER_SOURCE = """
            package com.acme.pricing;

            public class Order {
                private int total;
                public int getTotal() { return total; }
                public void setTotal(int total) { this.total = total; }
            }
            """;

    /** A rival for the shell's own {@code declare Person}: same binary name, different fields. */
    private static final String RIVAL_PERSON_SOURCE = """
            package shell;

            public class Person {
                private int unrelated;
                public int getUnrelated() { return unrelated; }
                public void setUnrelated(int unrelated) { this.unrelated = unrelated; }
            }
            """;

    private static final String IMPORTS_ORDER = """
            package shell;
            import com.acme.pricing.Order;
            rule "big order"
            when
                Order(total > 100)
            then
            end
            """;

    private static final String NAMES_ORDER_FULLY_QUALIFIED = """
            package shell;
            rule "big order"
            when
                com.acme.pricing.Order(total > 100)
            then
            end
            """;

    private static final String DECLARE_PERSON = """
            package shell;
            declare Person
                name : String
            end
            """;

    private static final String RULE_OVER_PERSON = """
            package shell;
            rule "greet"
            when
                Person(name != null)
            then
            end
            """;

    @Nested
    @DisplayName("the classloader the container gets is not the classloader the build gets")
    class BuildClassLoader {

        @Test
        @DisplayName("a type reachable only through the session classpath cannot be imported at all")
        void importFailsWhenTheBuilderIsGivenNoClassLoader(@TempDir Path temp) {
            CompiledClasses.intoDirectory(temp, "com.acme.pricing.Order", ORDER_SOURCE);

            List<Message> errors = new Build().write("rule-order", IMPORTS_ORDER)
                    .buildWithoutClassLoader();

            assertThat(errors).isNotEmpty();
            // The diagnostic is backwards: the package is what does not exist, the class is what
            // does. This is the misleading message the constraint records.
            assertThat(text(errors)).contains("com.acme.pricing.Order").contains("resolves to a package");
        }

        @Test
        @DisplayName("nor named by its fully-qualified name")
        void fullyQualifiedNameFailsToo(@TempDir Path temp) {
            CompiledClasses.intoDirectory(temp, "com.acme.pricing.Order", ORDER_SOURCE);

            List<Message> errors = new Build().write("rule-order", NAMES_ORDER_FULLY_QUALIFIED)
                    .buildWithoutClassLoader();

            assertThat(errors).isNotEmpty();
        }

        @Test
        @DisplayName("the control: newKieBuilder(fileSystem, classLoader) resolves both spellings")
        void bothSpellingsResolveWhenTheBuilderIsGivenTheClassLoader(@TempDir Path temp) {
            URLClassLoader sessionClassLoader = classLoaderOver(temp);

            assertThat(new Build().write("rule-order", IMPORTS_ORDER).buildWith(sessionClassLoader))
                    .isEmpty();
            assertThat(new Build().write("rule-order", NAMES_ORDER_FULLY_QUALIFIED)
                    .buildWith(sessionClassLoader)).isEmpty();
        }

        private URLClassLoader classLoaderOver(Path temp) {
            Path classes = CompiledClasses.intoDirectory(temp, "com.acme.pricing.Order", ORDER_SOURCE);
            return urlClassLoader(classes);
        }
    }

    @Nested
    @DisplayName("an appended entry can invalidate what already built")
    class PoisoningAppend {

        @Test
        @DisplayName("a rival class stops an already-built declare, and the live session survives it")
        void aRivalClassBreaksTheNextBuildButNotTheRunningSession(@TempDir Path temp) {
            Build build = new Build()
                    .write("declare-person", DECLARE_PERSON)
                    .write("rule-greet", RULE_OVER_PERSON);
            URLClassLoader clean = urlClassLoader();
            assertThat(build.buildWith(clean)).isEmpty();
            KieSession session = build.newSession(clean);
            session.insert("anything");

            Path rival = CompiledClasses.intoDirectory(temp, "shell.Person", RIVAL_PERSON_SOURCE);
            URLClassLoader poisoned = urlClassLoader(rival);

            // Nothing in the KieFileSystem changed; only the classloader did.
            List<Message> errors = build.buildWith(poisoned);
            assertThat(errors).isNotEmpty();
            assertThat(text(errors)).contains("Person");

            // The no-corruption guarantee holds at the moment of the append: the running session is
            // untouched.
            assertThat(session.getFactCount()).isEqualTo(1);
            assertThat(session.getKieBase().getFactType("shell", "Person")).isNotNull();
            session.dispose();
        }

        @Test
        @DisplayName("and it keeps failing: the entry cannot be taken back by rebuilding")
        void everySubsequentBuildFailsToo(@TempDir Path temp) {
            Build build = new Build()
                    .write("declare-person", DECLARE_PERSON)
                    .write("rule-greet", RULE_OVER_PERSON);
            assertThat(build.buildWith(urlClassLoader())).isEmpty();

            Path rival = CompiledClasses.intoDirectory(temp, "shell.Person", RIVAL_PERSON_SOURCE);
            URLClassLoader poisoned = urlClassLoader(rival);

            assertThat(build.buildWith(poisoned)).isNotEmpty();
            assertThat(build.buildWith(poisoned)).isNotEmpty();

            // The unbroken control, on the same file system: it is the classloader that
            // poisons the build, not anything left behind by the failed one.
            assertThat(build.buildWith(urlClassLoader())).isEmpty();
        }
    }

    // ------------------------------------------------------------------------------- the rig

    private static URLClassLoader urlClassLoader(Path... entries) {
        URL[] urls = new URL[entries.length];
        for (int i = 0; i < entries.length; i++) {
            try {
                urls[i] = entries[i].toUri().toURL();
            } catch (java.net.MalformedURLException e) {
                throw new IllegalStateException(e);
            }
        }
        return new URLClassLoader(urls, SessionClasspathContractTest.class.getClassLoader());
    }

    private static String text(List<Message> messages) {
        return messages.stream().map(Message::getText).reduce("", (a, b) -> a + "\n" + b);
    }

    /**
     * One {@code KieFileSystem} rebuilt as often as a test likes, with a different classloader
     * each time - the whole point of these two constraints. Deliberately not
     * {@code SessionFixture}, which builds incrementally and takes no classloader.
     */
    private static final class Build {

        private final KieServices kieServices = KieServices.get();
        private final ReleaseId releaseId = KieServices.get().newReleaseId(
                "dev.kierat.test", "classpath-" + SEQUENCE.incrementAndGet(), "1.0.0");
        private final KieFileSystem fileSystem = KieServices.get().newKieFileSystem();

        private Build() {
            fileSystem.generateAndWritePomXML(releaseId);
        }

        Build write(String name, String drl) {
            fileSystem.write("src/main/resources/shell/" + name + ".drl", drl);
            return this;
        }

        List<Message> buildWithoutClassLoader() {
            return SessionFixture.capturingConsoleReturning(
                    () -> kieServices.newKieBuilder(fileSystem).buildAll()
                            .getResults().getMessages(Message.Level.ERROR));
        }

        List<Message> buildWith(ClassLoader classLoader) {
            return SessionFixture.capturingConsoleReturning(
                    () -> kieServices.newKieBuilder(fileSystem, classLoader).buildAll()
                            .getResults().getMessages(Message.Level.ERROR));
        }

        KieSession newSession(ClassLoader classLoader) {
            KieContainer container = kieServices.newKieContainer(releaseId, classLoader);
            return container.newKieSession();
        }
    }
}
