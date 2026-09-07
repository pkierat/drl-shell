package dev.kierat.drlshell.command;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.SnippetStore;

/**
 * {@code /list [--all | <kind> | <id>]}: the first production caller of {@code SnippetStore}'s
 * own enumeration.
 *
 * <p>One argument only - no combination of {@code --all} with a kind filter, mirroring how
 * earlier commands report an unsupported shape as a {@code NoOp} naming it rather than
 * guessing what was meant. Never touches {@code FactCodec}: a snippet's headline is its own
 * first line of text, no reflection involved.
 */
final class ListCommand implements ShellCommand {

    private final SnippetStore snippetStore;

    ListCommand(Shell shell) {
        this.snippetStore = shell.snippetStore();
    }

    @Override
    public String name() {
        return "list";
    }

    @Override
    public String syntax() {
        return "/list [--all | <kind> | <id>]";
    }

    @Override
    public String help() {
        return "List the session's snippets, filtered by status or kind, or shown in full by id.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/list rules";
    }

    // X2 (docs/tasks/M18/us-42-us-43.adoc) leaves open whether an attached session should
    // instead be gated on SOURCE_OF - SnippetStore's own status/kind bookkeeping (ACTIVE,
    // REPLACED, ...) has no engine equivalent at all today, so this is what the current
    // implementation actually needs, not a guess at what X2 will eventually decide.
    @Override
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return listing(false, null);
        }
        if (trimmed.equals("--all")) {
            return listing(true, null);
        }
        Optional<SnippetKind> kind = SnippetKind.fromFilterKeyword(trimmed);
        if (kind.isPresent()) {
            return listing(false, kind.get());
        }
        Optional<Integer> id = parseId(trimmed);
        if (id.isPresent()) {
            return showOne(id.get());
        }
        return new Outcome.NoOp("'" + trimmed + "' is not a recognized /list argument - "
                + "expected --all, a kind (types, rules, ...), or a snippet id");
    }

    private Outcome listing(boolean includeEveryStatus, @Nullable SnippetKind kindFilter) {
        List<Outcome.SnippetSummary> rows = snippetStore.all().stream()
                .filter(snippet -> includeEveryStatus || snippet.status() == SnippetStatus.ACTIVE)
                .filter(snippet -> kindFilter == null || snippet.kind() == kindFilter)
                .map(snippet -> new Outcome.SnippetSummary(
                        snippet.id().value(), snippet.kind(), snippet.status(), headline(snippet)))
                .toList();
        return new Outcome.SnippetsListed(rows);
    }

    private Outcome showOne(int id) {
        return snippetStore.byId(new SnippetId(id))
                .<Outcome>map(snippet -> new Outcome.SnippetShown(
                        snippet.id().value(), snippet.kind(), snippet.status(), snippet.verbatimSource()))
                .orElseGet(() -> new Outcome.NoOp("no such snippet " + id));
    }

    private static String headline(Snippet snippet) {
        return snippet.verbatimSource().lines().findFirst().orElse("").strip();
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
