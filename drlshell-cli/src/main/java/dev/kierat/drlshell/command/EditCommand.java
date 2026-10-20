package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.kierat.drlshell.EditResult;
import dev.kierat.drlshell.EditorInvoker;
import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.ScriptRunner;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStore;

/**
 * {@code /edit [id]}: opens the pending snippet, a recorded one, or a blank buffer in an external
 * editor, then replays whatever comes back exactly as {@code /open} replays a file - the same
 * replay primitive, for a single unit of text instead of a whole file.
 *
 * <p>Never touches a terminal itself. The editor gateway is read fresh on every call, because
 * the shell only learns it has a real terminal to hand off to after this command is already
 * constructed.
 *
 * <p><b>An absent gateway and a present one that fails are two different claims.</b> Absent - a
 * script, a pipe, or a startup option, where nothing was ever wired in - must degrade cleanly:
 * a skipped warning that never halts a script running without {@code --keep-going}. Present but
 * failing is a genuine error naming what to configure, because a real launch was attempted and
 * nothing could start.
 *
 * <p>A pending snippet is never cleared before the editor is known to have produced a change:
 * an unchanged, unavailable or abandoned result leaves it exactly as it was. Only a real edit discards it,
 * through the same {@code /cancel} the author could have typed. That cancel's own outcome is
 * deliberately discarded rather than rendered, since the replay's outcome supersedes it.
 */
final class EditCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    private final Supplier<Optional<String>> pendingSnippetText;
    private final Supplier<Optional<EditorInvoker>> editorInvoker;
    private final Function<String, Optional<Outcome>> executor;
    private final BooleanSupplier isPending;

    EditCommand(Shell shell) {
        this.snippetStore = shell.snippetStore();
        this.pendingSnippetText = shell::pendingSnippetText;
        this.editorInvoker = shell::editorInvoker;
        this.executor = shell::execute;
        this.isPending = shell::isPending;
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
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        Optional<EditorInvoker> invoker = editorInvoker.get();
        if (invoker.isEmpty()) {
            // No terminal was ever wired in - a script, a pipe, or a startup option - so there
            // is nothing to attempt. A warning rather than an error: this must not stop a script
            // running without --keep-going.
            return new Outcome.NoOp("/edit requires an interactive session - skipped");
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
                return new Outcome.NoOp("'" + trimmed + "' is not a recognized /edit argument - expected a snippet id");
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
            // The editor ran and the author said no. Deliberately not folded into the
            // Unchanged arm above: whether the text changed is a question about the diff, and
            // the answer here was about the edit. Nothing is replayed and no /cancel is issued,
            // so a pending buffer survives untouched - which is the whole of an abandoned edit's second
            // scenario, and is a property of *where* this arm sits rather than of any guard.
            case EditResult.Abandoned(int exitStatus) -> new Outcome.EditAbandoned(exitStatus);
            case EditResult.Edited(String content) -> {
                if (editingPending) {
                    // Discards the abandoned draft before replaying. Deliberately not rendered:
                    // the replay's own outcome below is what the author asked to see.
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
