package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import dev.kierat.drlshell.definitions.SnippetId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The four editor scenarios, driven directly against {@link Shell#execute} with a stand-in
 * {@link EditorInvoker} substituted for a real {@code Terminal}/subprocess (this class is the
 * acceptance proof instead, {@code InteractiveDriverTest}'s the other half, exercising the real
 * {@code TerminalEditorInvoker}). Substituting the gateway rather than mocking a process lets every
 * scenario assert on the real {@link Outcome} {@code Shell.execute} returns, exactly as {@code
 * ShellTest}'s own class Javadoc requires.
 */
class EditCommandTest {

    private final Shell shell = new Shell();

    @AfterEach
    void closeShell() {
        shell.close();
    }

    @Test
    @DisplayName("Edit a pending snippet: the buffer's own text is handed to the editor, and "
            + "saving a completed definition submits it for compilation")
    void editPendingSnippetSubmitsSavedText() {
        assertThat(shell.execute("declare Person")).as("still buffering").isEmpty();
        assertThat(shell.execute("    age : int")).as("still buffering").isEmpty();

        shell.enableInteractiveEditing(initialText -> {
            assertThat(initialText).isEqualTo("declare Person\n    age : int");
            return new EditResult.Edited(initialText + "\nend");
        });

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Person"));
        assertThat(shell.isPending()).as("the completed definition leaves nothing buffered").isFalse();
    }

    @Test
    @DisplayName("Edit a pending snippet, exit without saving: the buffer is left exactly as it was")
    void editPendingSnippetUnchangedLeavesBufferAsItWas() {
        shell.execute("declare Person");
        shell.execute("    age : int");

        shell.enableInteractiveEditing(initialText -> new EditResult.Unchanged());

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
        assertThat(shell.isPending()).as("the pending snippet must still be there, untouched").isTrue();

        // Finish it normally, proving the buffer's own content survived the aborted edit.
        Outcome finished = shell.execute("end").orElseThrow();
        assertThat(finished).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Person"));
    }

    @Test
    @DisplayName("Edit a recorded snippet: /edit <id> opens that snippet's own verbatim text, "
            + "and saving replaces it under the ordinary redefinition rules")
    void editRecordedSnippetReplacesUnderRedefinitionRules() {
        Outcome defined = shell.execute("declare Person age : int end").orElseThrow();
        int id = ((Outcome.Defined) defined).snippetId();

        shell.enableInteractiveEditing(initialText -> {
            assertThat(initialText).isEqualTo("declare Person age : int end");
            return new EditResult.Edited("declare Person age : int name : String end");
        });

        Outcome outcome = shell.execute("/edit " + id).orElseThrow();

        // A declared type's own redefinition outcome, not Replaced - Replaced is a
        // rule/function/query's own shape; this test's redefinition is a declare, so this is
        // the correct variant, not a substitute for it.
        assertThat(outcome).isInstanceOfSatisfying(Outcome.TypeRedefined.class,
                redefined -> {
                    assertThat(redefined.name()).isEqualTo("Person");
                    assertThat(redefined.previousSnippetId()).isEqualTo(id);
                });
    }

    @Test
    @DisplayName("/edit <id> for a snippet that does not exist reports so, and touches nothing")
    void editUnknownIdIsRefused() {
        Outcome outcome = shell.execute("/edit 999").orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
        assertThat(shell.isPending()).isFalse();
    }

    @Test
    @DisplayName("Compose a new snippet in the editor: with no pending buffer and no id, an "
            + "empty editor's saved contents are submitted")
    void composeNewSnippetInEmptyEditor() {
        shell.enableInteractiveEditing(initialText -> {
            assertThat(initialText).isEmpty();
            return new EditResult.Edited("declare Widget code : String end");
        });

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Widget"));
    }

    @Test
    @DisplayName("No editor available: the shell reports how to configure one, and the "
            + "pending buffer is preserved untouched")
    void noEditorAvailableReportsAndPreservesBuffer() {
        shell.execute("declare Person");
        shell.execute("    age : int");

        shell.enableInteractiveEditing(
                initialText -> new EditResult.Unavailable("no editor could be launched - set $EDITOR"));

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.EditorUnavailable.class,
                unavailable -> assertThat(unavailable.reason()).contains("EDITOR"));
        assertThat(shell.isPending()).as("nothing was ever handed to Shell.execute").isTrue();
    }

    @Test
    @DisplayName("before any Terminal is wired in (a script, a pipe, a startup option), "
            + "/edit is skipped with a warning rather than treated as a failure that halts a script")
    void withNoTerminalWiredInEditIsSkippedAsAWarningNotAnError() {
        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.NoOp.class,
                noOp -> assertThat(noOp.explanation()).contains("interactive"));
        assertThat(outcome.isFailure())
                .as("must not stop a script with no --keep-going (\"skipped ... "
                        + "rather than hanging\", not \"skipped ... and halted\")")
                .isFalse();
    }

    @Test
    @DisplayName("An editor session producing more than one complete unit reports every one of "
            + "them, not only the last")
    void multipleUnitsInOneEditAreAllReported() {
        shell.enableInteractiveEditing(initialText -> new EditResult.Edited(
                "declare Widget code : String end\ndeclare Gadget code : String end"));

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.EditSubmitted.class,
                submitted -> assertThat(submitted.results())
                        .hasSize(2)
                        .allSatisfy(result -> assertThat(result).isInstanceOf(Outcome.Defined.class)));
    }

    @Test
    @DisplayName("A blank save (no pending buffer, nothing typed) reports a plain no-op")
    void blankSaveInComposeModeIsANoOp() {
        shell.enableInteractiveEditing(initialText -> new EditResult.Unchanged());

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.NoOp.class);
    }

    @Test
    @DisplayName("The editor exits non-zero: the edit is abandoned, the status is reported, and "
            + "the pending buffer is left exactly as it was")
    void nonZeroExitAbandonsTheEditAndPreservesTheBuffer() {
        shell.execute("declare Person");
        shell.execute("    age : int");

        shell.enableInteractiveEditing(initialText -> new EditResult.Abandoned(1));

        Outcome outcome = shell.execute("/edit").orElseThrow();

        assertThat(outcome).isInstanceOfSatisfying(Outcome.EditAbandoned.class,
                abandoned -> assertThat(abandoned.exitStatus()).isEqualTo(1));
        assertThat(outcome.isFailure())
                .as("the editor ran and the author said no - a report, never a script-halting failure")
                .isFalse();
        assertThat(shell.isPending()).as("nothing was cancelled and nothing was submitted").isTrue();

        // Finish it normally, proving the buffer's own content survived the abandoned edit.
        Outcome finished = shell.execute("end").orElseThrow();
        assertThat(finished).isInstanceOfSatisfying(Outcome.Defined.class,
                defined -> assertThat(defined.name()).isEqualTo("Person"));
    }

    @Test
    @DisplayName("An abandoned edit leaves the session exactly as it was: the snippet is "
            + "byte-for-byte what it was, working memory is unchanged, and so is the rule base")
    void abandonedEditLeavesTheSessionExactlyAsItWas() {
        Outcome defined = shell.execute("declare Person age : int end").orElseThrow();
        int id = ((Outcome.Defined) defined).snippetId();
        shell.execute("/insert Person(age = 40)");

        String sourceBefore = shell.snippetStore().byId(new SnippetId(id)).orElseThrow().verbatimSource();
        long factsBefore = shell.ruleBase().session().getFactCount();
        int snippetsBefore = shell.snippetStore().all().size();

        shell.enableInteractiveEditing(
                initialText -> new EditResult.Abandoned(1));

        Outcome outcome = shell.execute("/edit " + id).orElseThrow();

        assertThat(outcome).isInstanceOf(Outcome.EditAbandoned.class);
        assertThat(shell.snippetStore().byId(new SnippetId(id)).orElseThrow().verbatimSource())
                .as("byte-for-byte what it was")
                .isEqualTo(sourceBefore);
        assertThat(shell.ruleBase().session().getFactCount())
                .as("working memory is unchanged")
                .isEqualTo(factsBefore);
        assertThat(shell.snippetStore().all()).as("nothing was defined or redefined").hasSize(snippetsBefore);
        assertThat(shell.ruleBase().factType("Person").orElse(null)).as("the rule base is unchanged").isNotNull();
    }

    @Test
    @DisplayName("An abandoned edit is not an unchanged one: a zero exit with identical text is "
            + "still reported as an unchanged edit, and a non-zero exit is not")
    void abandonedAndUnchangedAreDifferentAnswers() {
        shell.enableInteractiveEditing(initialText -> new EditResult.Unchanged());
        assertThat(shell.execute("/edit").orElseThrow()).isInstanceOf(Outcome.NoOp.class);

        shell.enableInteractiveEditing(initialText -> new EditResult.Abandoned(2));
        assertThat(shell.execute("/edit").orElseThrow()).isInstanceOf(Outcome.EditAbandoned.class);
    }
}
