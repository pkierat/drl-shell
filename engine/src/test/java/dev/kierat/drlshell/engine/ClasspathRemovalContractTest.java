package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.kie.api.definition.type.FactType;

import dev.kierat.drlshell.fixtures.CompiledClasses;

/**
 * The two engine measurements {@code US-52} (`/classpath remove`) rests on, taken before any of
 * its code was written - {@code M1} and {@code M2} of
 * {@code docs/tasks/M15/milestone-nothing-left-undecided.adoc}.
 *
 * <p>Like every test in this package these assert how <em>Drools</em> behaves, not how this
 * project's code behaves, and they are the regression suite for the next engine upgrade. When one
 * fails, the engine has changed and {@code US-52}'s design needs revisiting - do not adjust the
 * assertion to make it pass.
 *
 * <p>Both answers are load-bearing in opposite directions. {@code M1} says a *narrower*
 * classloader is a thing {@code RuleBase.probeWith} can be asked about at all, which is what lets
 * a removal be refused before anything live is touched. {@code M2} says a rebuild really does
 * cost the facts - silently - which is what makes the confirmation, rather than a quiet swap,
 * the only honest design.
 */
class ClasspathRemovalContractTest {

    @TempDir
    Path tempDir;

    private static final String ORDER_SOURCE = """
            package com.acme;
            public class Order {
                private String id = "A-1";
                public String getId() { return id; }
            }
            """;

    @Test
    @DisplayName("M1: probeWith answers Rejected for a classloader that no longer carries a type "
            + "the session's own resources import - a narrower candidate is a question the probe "
            + "can be asked, not only a wider one")
    void probeWithANarrowerClassloaderRejectsWhatCanNoLongerResolve() {
        Path classes = CompiledClasses.intoDirectory(tempDir, "com.acme.Order", ORDER_SOURCE);

        try (RuleBase ruleBase = new RuleBase()) {
            ruleBase.classLoader().append(classes);
            RuleBase.BuildResult added = ruleBase.add("src/main/resources/shell/snippet-1.drl", """
                    package shell;
                    import com.acme.Order;
                    rule "order id"
                    when $o : Order()
                    then
                    end
                    """);
            assertThat(added)
                    .as("control: with the entry on the classpath, the rule builds")
                    .isInstanceOf(RuleBase.BuildResult.Success.class);

            // The candidate a removal would build against: same parent, none of the entries.
            try (URLClassLoader narrower =
                    new URLClassLoader(new URL[0], RuleBase.class.getClassLoader())) {
                RuleBase.BuildResult probe = ruleBase.probeWith(narrower);

                assertThat(probe)
                        .as("nothing in probeWith assumes the candidate is wider than the live loader")
                        .isInstanceOfSatisfying(RuleBase.BuildResult.Rejected.class,
                                rejected -> assertThat(rejected.failures())
                                        .as("and the failure names the resource that can no longer "
                                                + "compile, which is what a refusal reports")
                                        .isNotEmpty()
                                        .allSatisfy(failure -> assertThat(failure.path())
                                                .contains("snippet-1")));
            } catch (java.io.IOException e) {
                throw new AssertionError("closing a read-only candidate classloader", e);
            }

            assertThat(ruleBase.hasRule("order id"))
                    .as("and the probe touched nothing live - no container, no promotion")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("M2: a fresh rule base regenerates a declared type's class, so a fact carried "
            + "over by reference stops matching - and the engine says nothing about it")
    void aFactCarriedIntoAFreshRuleBaseStopsMatchingSilently() throws Exception {
        String declarePerson = """
                package shell;
                declare Person
                    age : int
                end
                """;
        String adultRule = """
                package shell;
                rule "adult"
                when Person(age >= 18)
                then
                end
                """;

        Object person;
        try (RuleBase original = new RuleBase()) {
            original.add("src/main/resources/shell/snippet-1.drl", declarePerson);
            original.add("src/main/resources/shell/snippet-2.drl", adultRule);

            FactType type = original.factType("Person").orElseThrow();
            person = type.newInstance();
            type.set(person, "age", 40);
            original.session().insert(person);

            assertThat(original.session().fireAllRules())
                    .as("control: in the rule base that generated the class, the fact matches")
                    .isEqualTo(1);
        }

        // The same content, rebuilt from scratch - what a classpath removal has to do, since the
        // session classloader is append-only within a generation (C-18, D-11).
        try (RuleBase rebuilt = new RuleBase()) {
            rebuilt.add("src/main/resources/shell/snippet-1.drl", declarePerson);
            rebuilt.add("src/main/resources/shell/snippet-2.drl", adultRule);

            assertThatCode(() -> rebuilt.session().insert(person))
                    .as("the carried-over fact is accepted without complaint - this is the "
                            + "silence C-3 describes, and why a removal must warn up front")
                    .doesNotThrowAnyException();

            assertThat(rebuilt.session().fireAllRules())
                    .as("but it matches nothing: the declared type's class was regenerated (C-14), "
                            + "so the old instance is an instance of a class this rule base has "
                            + "never heard of")
                    .isZero();
            assertThat(rebuilt.session().getFactCount())
                    .as("and it sits in working memory looking perfectly healthy")
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("C-26: a KieBuilder whose buildAll() reported errors installs no KieModule, so "
            + "newKieContainer throws rather than producing an empty container to inspect")
    void aFailedBuildLeavesNoKieModuleToContainerize() {
        org.kie.api.KieServices kieServices = org.kie.api.KieServices.get();
        org.kie.api.builder.ReleaseId releaseId = kieServices.newReleaseId(
                "dev.kierat.test", "no-module-" + System.nanoTime(), "1.0.0");
        org.kie.api.builder.KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.generateAndWritePomXML(releaseId);
        fileSystem.write("src/main/resources/shell/broken.drl", """
                package shell;
                rule "unresolvable"
                when NoSuchType()
                then
                end
                """);

        // The build reports its errors through Results, as always...
        assertThat(kieServices.newKieBuilder(fileSystem).buildAll().getResults()
                .getMessages(org.kie.api.builder.Message.Level.ERROR))
                .as("the failure is visible on the documented channel")
                .isNotEmpty();

        // ...but there is nothing behind it. This is why RuleBase's replaying constructor
        // catches rather than reading a second error channel: no container means no session,
        // no KieBase, and no way to ask what went wrong after the fact.
        assertThatThrownBy(() -> kieServices.newKieContainer(releaseId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Cannot find KieModule");
    }
}
