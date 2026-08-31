package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStore;

/**
 * {@code /edit [id]} (US-13): opens the pending snippet, a recorded one, or a blank buffer
 * in an external editor, then replays whatever comes back through {@link Shell#execute}
 * exactly as {@link OpenCommand} replays a file — "one primitive wearing three surfaces"
 * again, this time for a single unit of text instead of a whole file.
 *
 * <p>Never touches a {@code Terminal} itself — {@code editorInvoker} is read fresh on every
 * call (D-22's own "supplier, not a value" discipline, applied here because {@code Shell}
 * only learns it has a real terminal to hand off to after {@code EditCommand} is already
 * constructed). An <em>empty</em> {@code editorInvoker} (a script, a pipe, a startup option —
 * nothing ever called {@code Shell.enableInteractiveEditing}) is not the same claim as a
 * <em>present</em> one answering {@link EditResult.Unavailable} (a real, interactive launch
 * attempt that failed): the first is US-35's own "Interactive-only commands degrade cleanly"
 * — a skipped warning, never halting a script with no {@code --keep-going} — the second is
 * this story's own "No editor available" scenario, an error naming what to configure.
 *
 * <p>A pending snippet is never cleared before the editor is known to have produced a change
 * — {@link EditResult.Unchanged} and {@link EditResult.Unavailable} both leave it exactly as
 * it was (the story's own "exiting without saving leaves the buffer as it was" and "the
 * buffer is preserved"). Only {@link EditResult.Edited} discards it, via the same {@code
 * /cancel} the user could have typed themselves — its {@code Outcome} is deliberately
 * discarded, not rendered, since it is bookkeeping the replay's own {@code Outcome} already
 * supersedes.
 */
final class EditCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    private final Supplier<Optional<String>> pendingSnippetText;
    private final Supplier<Optional<EditorInvoker>> editorInvoker;
    private final Function<String, Optional<Outcome>> executor;
    private final BooleanSupplier isPending;

    EditCommand(SnippetStore snippetStore, Supplier<Optional<String>> pendingSnippetText,
            Supplier<Optional<EditorInvoker>> editorInvoker, Function<String, Optional<Outcome>> executor,
            BooleanSupplier isPending) {
        this.snippetStore = snippetStore;
        this.pendingSnippetText = pendingSnippetText;
        this.editorInvoker = editorInvoker;
        this.executor = executor;
        this.isPending = isPending;
    }

    @Override
    public String name() {
        return "edit";
    }

    @Override
    public String syntax() {
        return "/edit [id]";
    }

    @Override
    public String help() {
        return "Open a pending, recorded, or blank snippet in an external editor and submit the result.";
    }

    @Override
    public String topic() {
        return "Defining the Rule Base";
    }

    @Override
    public String example() {
        return "/edit 4";
    }

    @Override
    public Outcome execute(String arguments) {
        Optional<EditorInvoker> invoker = editorInvoker.get();
        if (invoker.isEmpty()) {
            // US-35's own "Interactive-only commands degrade cleanly": no Terminal was ever
            // wired in at all — a script, a pipe, or a startup option — so there is nothing
            // to even attempt. A warning, not an error (Outcome.NoOp): this must not stop a
            // script that has no --keep-going, the same way a suppressed diagnostic never
            // does (P-8's own "skipped ... rather than hanging", not "skipped ... and halted").
            return new Outcome.NoOp("/edit requires an interactive session — skipped");
        }

        String trimmed = arguments.strip();
        String initialText;
        boolean editingPending = false;

        if (trimmed.isEmpty()) {
            Optional<String> pending = pendingSnippetText.get();
            if (pending.isPresent()) {
                initialText = pending.get();
                editingPending = true;
            } else {
                initialText = "";
            }
        } else {
            Optional<Integer> id = parseId(trimmed);
            if (id.isEmpty()) {
                return new Outcome.NoOp("'" + trimmed + "' is not a recognized /edit argument — expected a snippet id");
            }
            Optional<Snippet> snippet = snippetStore.byId(new SnippetId(id.get()));
            if (snippet.isEmpty()) {
                return new Outcome.NoOp("no such snippet " + id.get());
            }
            initialText = snippet.get().verbatimSource();
        }

        EditResult result = invoker.get().invoke(initialText);
        return switch (result) {
            case EditResult.Unavailable(String reason) -> new Outcome.EditorUnavailable(reason);
            case EditResult.Unchanged ignored -> new Outcome.NoOp("no changes made");
            case EditResult.Edited(String content) -> {
                if (editingPending) {
                    // Discards the abandoned draft before replaying — deliberately not
                    // rendered, since the replay's own Outcome(s) below are what the user
                    // actually asked to see.
                    executor.apply("/cancel");
                }
                yield replay(content);
            }
        };
    }

    private Outcome replay(String content) {
        List<String> lines = content.lines().toList();
        List<Outcome> results = new ArrayList<>();
        ScriptRunner.replay(lines, executor, isPending, (fileLine, outcome) -> {
            results.add(outcome);
            return true;
        });
        return switch (results.size()) {
            case 0 -> new Outcome.NoOp("nothing to submit");
            case 1 -> results.get(0);
            default -> new Outcome.EditSubmitted(List.copyOf(results));
        };
    }

    private static Optional<Integer> parseId(String text) {
        try {
            int value = Integer.parseInt(text);
            return value < 1 ? Optional.empty() : Optional.of(value);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
