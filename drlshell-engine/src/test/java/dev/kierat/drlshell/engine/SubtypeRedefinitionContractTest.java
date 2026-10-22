package dev.kierat.drlshell.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.KieServices;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.ReleaseId;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

/**
 * What a declared subtype does to a container's in-place update, measured against the engine
 * directly. When a genuine declaration change regenerates the declared classes, {@code
 * KieContainerImpl.reinitModifiedClasses} clears the class store and then defines every
 * regenerated class in the iteration order of a {@code HashSet} of their names. A subtype that
 * comes up before its supertype makes the JVM load the supertype, which is not in the cleared
 * store yet, and the update throws a {@code LinkageError} - after which the container holds a
 * half-defined set of classes. Which pairs fail depends on the names' hashes alone, never on
 * declaration order. A container built afresh on the same release defines classes lazily, by name,
 * with every class's bytes available, and has no such order.
 *
 * <p>These assert how Drools behaves, not how the shell does: when one fails, the engine changed
 * and the recovery that rests on it needs revisiting.
 */
class SubtypeRedefinitionContractTest {

    private final KieServices kieServices = KieServices.get();

    @Test
    @DisplayName("redefining an unrelated type fails the in-place update when a subtype's name comes up first")
    void anUnluckyPairFailsTheInPlaceUpdate() {
        Fixture fixture = new Fixture("Base", "Person");

        Throwable thrown = catchThrowable(fixture::redefineOrderInPlace);

        assertThat(thrown).isInstanceOf(LinkageError.class);
    }

    @Test
    @DisplayName("the same change succeeds in place when the supertype's name comes up first")
    void aLuckyPairUpdatesInPlace() {
        Fixture fixture = new Fixture("Zebra", "Animal");

        assertThat(catchThrowable(fixture::redefineOrderInPlace)).isNull();
    }

    @Test
    @DisplayName("after the failed update, a fresh container on the same release builds the subtype and matches it")
    void aFreshContainerOnTheSameReleaseWorks() throws Exception {
        Fixture fixture = new Fixture("Base", "Person");
        catchThrowable(fixture::redefineOrderInPlace);

        KieContainer fresh = kieServices.newKieContainer(fixture.releaseId);
        KieSession session = fresh.newKieSession();
        FactType person = session.getKieBase().getFactType("shell", "Person");
        Object ann = person.newInstance();
        person.set(ann, "name", "Ann");
        session.insert(ann);

        assertThat(session.fireAllRules()).as("the rule over the supertype matches the subtype").isEqualTo(1);
        assertThat(session.getKieBase().getFactType("shell", "Order").getField("note")).isNotNull();
        session.dispose();
        fresh.dispose();
    }

    /** A supertype, a subtype of it, an unrelated type, and a rule over the supertype, live. */
    private final class Fixture {

        private final ReleaseId releaseId;
        private final KieFileSystem fileSystem;
        private final KieContainer container;

        Fixture(String supertype, String subtype) {
            releaseId = kieServices.newReleaseId("dev.kierat.shell", "subtype-" + supertype + "-" + subtype
                    + "-" + System.nanoTime(), "1.0.0");
            fileSystem = kieServices.newKieFileSystem();
            fileSystem.generateAndWritePomXML(releaseId);
            fileSystem.write("src/main/resources/shell/p1.drl",
                    "package shell;\ndeclare " + supertype + "\n    name : String\nend\n");
            fileSystem.write("src/main/resources/shell/p2.drl",
                    "package shell;\ndeclare " + subtype + " extends " + supertype + "\n    age : int\nend\n");
            fileSystem.write("src/main/resources/shell/p3.drl",
                    "package shell;\ndeclare Order\n    total : double\nend\n");
            fileSystem.write("src/main/resources/shell/p4.drl",
                    "package shell;\nrule \"named\" when " + supertype + "() then end\n");
            assertThat(kieServices.newKieBuilder(fileSystem).buildAll().getResults().getMessages()).isEmpty();
            container = kieServices.newKieContainer(releaseId);
            container.newKieSession();
        }

        void redefineOrderInPlace() {
            fileSystem.delete("src/main/resources/shell/p3.drl");
            fileSystem.write("src/main/resources/shell/p5.drl",
                    "package shell;\ndeclare Order\n    total : double\n    note : String\nend\n");
            assertThat(kieServices.newKieBuilder(fileSystem).buildAll().getResults().getMessages()).isEmpty();
            container.updateToVersion(releaseId);
        }
    }
}
