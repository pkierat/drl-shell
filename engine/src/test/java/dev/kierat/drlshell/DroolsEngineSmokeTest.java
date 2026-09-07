package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.kie.api.KieServices;
import org.kie.api.builder.KieBuilder;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;
import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieContainer;
import org.kie.api.runtime.KieSession;

/**
 * Verifies that the project's Drools dependencies can do what the shell fundamentally
 * requires: compile a DRL string at runtime, generate a declared fact type, insert an
 * instance of it and fire a rule that writes to a global.
 */
class DroolsEngineSmokeTest {

    private static final String DRL = """
            package smoke;

            global java.util.List adults;

            declare Person
                name : String
                age  : int
            end

            rule "adult"
            when
                $p : Person(age >= 18)
            then
                adults.add($p.getName());
            end
            """;

    @Test
    void compilesDrlAtRuntimeAndFiresARuleAgainstADeclaredType() throws Exception {
        KieServices kieServices = KieServices.get();
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.write("src/main/resources/smoke.drl", DRL);

        KieBuilder builder = kieServices.newKieBuilder(fileSystem).buildAll();
        assertThat(builder.getResults().getMessages(Message.Level.ERROR))
                .as("DRL must compile at runtime")
                .isEmpty();

        KieContainer container =
                kieServices.newKieContainer(kieServices.getRepository().getDefaultReleaseId());
        KieSession session = container.newKieSession();
        try {
            List<String> adults = new ArrayList<>();
            session.setGlobal("adults", adults);

            FactType personType = session.getKieBase().getFactType("smoke", "Person");
            assertThat(personType).as("declared types must be reachable by name").isNotNull();

            session.insert(person(personType, "Ann", 30));
            session.insert(person(personType, "Bob", 12));

            assertThat(session.fireAllRules()).isEqualTo(1);
            assertThat(adults).containsExactly("Ann");
            assertThat(session.getObjects()).hasSize(2);
        } finally {
            session.dispose();
        }
    }

    private static Object person(FactType type, String name, int age) throws Exception {
        Object fact = type.newInstance();
        type.set(fact, "name", name);
        type.set(fact, "age", age);
        return fact;
    }
}
