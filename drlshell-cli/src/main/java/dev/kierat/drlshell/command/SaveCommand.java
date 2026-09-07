package dev.kierat.drlshell.command;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.WordBoundaryMatcher;
import dev.kierat.drlshell.definitions.DrlWriter;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.SnippetStore;

/**
 * {@code /save <path> [<id> ...] [--force]}: writes every active definition - or a named subset,
 * plus whatever a whole-word scan finds mentioned inside it - as one standalone DRL file.
 *
 * <p>Never reads working memory. Nothing here touches a fact, a global's value or a handle id,
 * by construction: this class only ever hands the writer snippets. An existing target reuses the
 * pending-confirmation mechanism {@code /drop} already uses, unchanged, and a write is always
 * to a temporary file followed by an atomic move, so an unwritable target never leaves a partial
 * file behind.
 */
final class SaveCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    private final Consumer<Supplier<Outcome>> requestConfirmation;
    // A Supplier, not a captured value, so a /set package typed mid-session reaches the very
    // next /save.
    private final Supplier<String> packageName;

    SaveCommand(Shell shell) {
        this.snippetStore = shell.snippetStore();
        this.requestConfirmation = shell::requestConfirmation;
        this.packageName = shell::packageName;
    }

    @Override
    public String name() {
        return "save";
    }

    @Override
    public String syntax() {
        return "/save <path> [<id> ...] [--force]";
    }

    @Override
    public String help() {
        return "Write the session's definitions to a standalone DRL file.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/save rules.drl";
    }

    @Override
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/save requires a file path");
        }

        // Split first, then remove every --force token wherever it appears, rather than
        // special-casing its position in the raw string: the advertised syntax presents flag
        // position as free, as it is for every other flag-bearing command here.
        List<String> tokens = new ArrayList<>(List.of(trimmed.split("\\s+")));
        boolean force = tokens.remove("--force");
        if (tokens.isEmpty()) {
            return new Outcome.NoOp("/save requires a file path");
        }
        Path path;
        try {
            path = Path.of(tokens.get(0));
        } catch (InvalidPathException e) {
            // Path.of throws for a path no filesystem could hold - an embedded NUL byte, say -
            // and this outcome says something more useful than the generic backstop would.
            return new Outcome.SaveFailed(tokens.get(0), "not a usable path");
        }

        List<Snippet> selected;
        if (tokens.size() == 1) {
            selected = snippetStore.all().stream().filter(s -> s.status() == SnippetStatus.ACTIVE).toList();
        } else {
            List<Snippet> named = new ArrayList<>();
            for (int i = 1; i < tokens.size(); i++) {
                Optional<Integer> id = parseId(tokens.get(i));
                Optional<Snippet> snippet = id.flatMap(value -> snippetStore.byId(new SnippetId(value)))
                        .filter(s -> s.status() == SnippetStatus.ACTIVE);
                if (snippet.isEmpty()) {
                    return new Outcome.NoOp("no such snippet " + tokens.get(i));
                }
                named.add(snippet.get());
            }
            selected = withMentionedSnippets(named);
        }

        String content = DrlWriter.write(packageName.get(), selected);
        int count = selected.size();

        if (Files.exists(path) && !force) {
            requestConfirmation.accept(() -> writeAndReport(path, content, count));
            return new Outcome.OverwriteConfirmationRequired(path.toString());
        }
        return writeAndReport(path, content, count);
    }

    /**
     * {@code named}, plus every other active snippet whose defined name is mentioned as a whole
     * word inside one of {@code named}'s own sources. One level only, never transitive, and a
     * text scan rather than a dependency graph over a parsed syntax tree.
     */
    private List<Snippet> withMentionedSnippets(List<Snippet> named) {
        Set<SnippetId> ids = new LinkedHashSet<>();
        for (Snippet snippet : named) {
            ids.add(snippet.id());
        }
        List<Snippet> active = snippetStore.all().stream().filter(s -> s.status() == SnippetStatus.ACTIVE).toList();
        // The same candidate names repeat once per outer iteration, so each distinct name's
        // pattern is compiled once here and reused rather than recompiled on every combination.
        // A local map, not a field - nothing outlives this call.
        Map<String, Pattern> patternsByName = new HashMap<>();
        for (Snippet snippet : named) {
            for (Snippet candidate : active) {
                if (ids.contains(candidate.id())) {
                    continue;
                }
                Pattern pattern = patternsByName.computeIfAbsent(
                        candidate.definedName(), WordBoundaryMatcher::wholeWordPattern);
                if (pattern.matcher(snippet.verbatimSource()).find()) {
                    ids.add(candidate.id());
                }
            }
        }
        return ids.stream().map(id -> snippetStore.byId(id).orElseThrow()).toList();
    }

    private static Outcome writeAndReport(Path path, String content, int count) {
        Path parent = path.toAbsolutePath().getParent();
        if (parent == null) {
            // getParent() answers null for a filesystem root - there is no directory to write a
            // file named "/" into, and no candidate to name below.
            return new Outcome.SaveFailed(path.toString(), "not a writable file path: " + path);
        }
        if (!Files.isDirectory(parent)) {
            // Checked before touching the filesystem for real. Otherwise the reason reported
            // would be the failed temp-file creation, naming a temporary file the author never
            // asked about instead of the actual problem.
            return new Outcome.SaveFailed(path.toString(), "no such directory: " + parent);
        }

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(parent, "save", ".drl.tmp");
            Files.writeString(tempFile, content);
            try {
                Files.move(tempFile, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, path, StandardCopyOption.REPLACE_EXISTING);
            }
            tempFile = null;
            return new Outcome.Saved(path.toString(), count);
        } catch (IOException e) {
            return new Outcome.SaveFailed(path.toString(), e.getMessage());
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Best effort only: the temp file was never the target path, so leaving it
                    // behind never breaks the "no partial file" guarantee.
                }
            }
        }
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
