package dev.kierat.drlshell.definitions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.kie.api.KieServices;
import org.kie.api.builder.KieBuilder;
import org.kie.api.builder.KieFileSystem;
import org.kie.api.builder.Message;

/**
 * {@code DrlWriter} (US-29 task T2): {@code PreambleBuilder}'s inverse (solution-design.adoc
 * D-3's own amendment) - one package line, then each selected snippet's own verbatim body, in
 * the story's own file order (package, imports, globals, declares, functions, queries,
 * rules), never {@code PreambleBuilder}'s per-resource repetition.
 */
class DrlWriterTest {

    private static final Snippet DECLARE_PERSON = new Snippet.Declaration(
            new SnippetId(1), "Person", "declare Person\n    name : String\n    age  : int\nend",
            "src/main/resources/shell/snippet-1.drl", SnippetStatus.ACTIVE);

    private static final Snippet RULE_ADULT = new Snippet.Rule(
            new SnippetId(2), "adult",
            "rule \"adult\"\nwhen\n    $p : Person(age >= 18)\nthen\nend",
            "src/main/resources/shell/snippet-2.drl", SnippetStatus.ACTIVE);

    @Test
    @DisplayName("T2's own first failing test: an empty snippet list produces just the "
            + "package line")
    void emptySnippetListProducesJustThePackageLine() {
        assertThat(DrlWriter.write("rules", List.of())).isEqualTo("package rules;\n");
    }

    @Test
    @DisplayName("declares are written before rules regardless of the order the snippets "
            + "were passed in - the story's own file order, not incidental list order")
    void declaresAreWrittenBeforeRulesRegardlessOfPassedOrder() {
        String written = DrlWriter.write("rules", List.of(RULE_ADULT, DECLARE_PERSON));

        assertThat(written.indexOf("declare Person")).isLessThan(written.indexOf("rule \"adult\""));
    }

    @Test
    @DisplayName("each snippet's own verbatim source is written unchanged")
    void eachSnippetsOwnVerbatimSourceIsWrittenUnchanged() {
        String written = DrlWriter.write("rules", List.of(DECLARE_PERSON));

        assertThat(written).contains(DECLARE_PERSON.verbatimSource());
    }

    @Test
    @DisplayName("post-M9 review T6: within one kind, snippets are written in SnippetId order, "
            + "never the caller's own list order - SaveCommand's own subset path "
            + "(withMentionedSnippets) hands a dependency to this class after the snippet that "
            + "named it, which /open then refuses to read back if this class trusted that order")
    void withinOneKindSnippetsAreOrderedByIdRegardlessOfListOrder() {
        Snippet declareParent = new Snippet.Declaration(
                new SnippetId(1), "Parent", "declare Parent\n    name : String\nend",
                "src/main/resources/shell/snippet-1.drl", SnippetStatus.ACTIVE);
        Snippet declareChild = new Snippet.Declaration(
                new SnippetId(2), "Child", "declare Child extends Parent\n    age : int\nend",
                "src/main/resources/shell/snippet-2.drl", SnippetStatus.ACTIVE);

        // The caller (SaveCommand's own withMentionedSnippets) hands the explicitly named
        // snippet (Child, id 2) first and the dependency it pulled in (Parent, id 1) second -
        // the exact order a "/save out.drl 2" produces.
        String written = DrlWriter.write("rules", List.of(declareChild, declareParent));

        assertThat(written.indexOf("declare Parent")).isLessThan(written.indexOf("declare Child"));
    }

    @Test
    @DisplayName("post-M11 review V2: a base type REDEFINED after its subtype still precedes it "
            + "- SnippetId order is only a proxy for dependency order, and redefinition breaks it")
    void aRedefinedBaseTypeStillPrecedesItsSubtype() {
        Snippet declareChild = new Snippet.Declaration(
                new SnippetId(2), "Child", "declare Child extends Parent\n    age : int\nend",
                "src/main/resources/shell/snippet-2.drl", SnippetStatus.ACTIVE);
        // Parent redefined after Child was declared, so the currently ACTIVE Parent carries a
        // HIGHER id than the Child that extends it - an ordinary edit, and one plain
        // "/save out.drl" (no ids at all) reproduces. T6's id sort writes Child first here, and
        // /open then refuses the file this shell just wrote.
        Snippet redefinedParent = new Snippet.Declaration(
                new SnippetId(3), "Parent", "declare Parent\n    name : String\n    note : String\nend",
                "src/main/resources/shell/snippet-3.drl", SnippetStatus.ACTIVE);

        String written = DrlWriter.write("rules", List.of(declareChild, redefinedParent));

        assertThat(written.indexOf("declare Parent")).isLessThan(written.indexOf("declare Child"));
    }

    @Test
    @DisplayName("post-M11 review V2: a declared type used as another's FIELD type also precedes "
            + "it - /open refuses a forward field reference exactly as it refuses an extends one")
    void aFieldsTypeStillPrecedesTheTypeThatUsesIt() {
        Snippet usesB = new Snippet.Declaration(
                new SnippetId(2), "A", "declare A\n    b : B\nend",
                "src/main/resources/shell/snippet-2.drl", SnippetStatus.ACTIVE);
        Snippet redefinedB = new Snippet.Declaration(
                new SnippetId(3), "B", "declare B\n    n : int\nend",
                "src/main/resources/shell/snippet-3.drl", SnippetStatus.ACTIVE);

        String written = DrlWriter.write("rules", List.of(usesB, redefinedB));

        assertThat(written.indexOf("declare B")).isLessThan(written.indexOf("declare A"));
    }

    @Test
    @DisplayName("post-M11 review V2: two declares that reference each other cannot be ordered, "
            + "and fall back to id order rather than looping or dropping one")
    void aMutualReferenceFallsBackToIdOrder() {
        Snippet a = new Snippet.Declaration(
                new SnippetId(4), "A", "declare A\n    b : B\nend",
                "src/main/resources/shell/snippet-4.drl", SnippetStatus.ACTIVE);
        Snippet b = new Snippet.Declaration(
                new SnippetId(5), "B", "declare B\n    a : A\nend",
                "src/main/resources/shell/snippet-5.drl", SnippetStatus.ACTIVE);

        String written = DrlWriter.write("rules", List.of(b, a));

        assertThat(written).contains("declare A").contains("declare B");
        assertThat(written.indexOf("declare A"))
                .as("neither can precede the other, so the id sequence decides")
                .isLessThan(written.indexOf("declare B"));
    }

    @Test
    @DisplayName("the output compiles as a standalone DRL resource, fed to a fresh "
            + "KieBuilder - not merely inspected as text (P-3)")
    void theOutputCompilesAsAStandaloneDrlResource() {
        String written = DrlWriter.write("rules", List.of(DECLARE_PERSON, RULE_ADULT));

        KieServices kieServices = KieServices.get();
        KieFileSystem fileSystem = kieServices.newKieFileSystem();
        fileSystem.write("src/main/resources/rules/exported.drl", written);
        KieBuilder builder = kieServices.newKieBuilder(fileSystem);
        builder.buildAll();

        List<Message> errors = builder.getResults().getMessages(Message.Level.ERROR);
        assertThat(errors).as("compile errors: %s", errors).isEmpty();
    }
}
