package dev.kierat.drlshell;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import dev.kierat.drlshell.definitions.DrlWriter;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.SnippetStore;

/**
 * {@code /save <path> [<id> ...] [--force]} (US-29): the registry's twelfth and last
 * milestone entry. Writes every active definition — or a named subset, plus whatever else a
 * direct word-boundary scan finds mentioned inside it (`user-stories.adoc`'s own `US-29`
 * amendment) — as one standalone DRL file via {@link DrlWriter}.
 *
 * <p>Never reads working memory: nothing here touches a fact, a global's value or a handle
 * id, by construction — this class only ever hands {@link DrlWriter} {@link Snippet}s. An
 * existing target reuses {@code D-21}'s pending-confirmation mechanism (US-27's own
 * {@code DropCommand}, unchanged), and a write is always temp-file-then-atomic-move, never
 * direct, so an unwritable target never leaves a partial file behind.
 */
final class SaveCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    private final Consumer<Supplier<Outcome>> requestConfirmation;
    // D-22-style: a Supplier, not a captured value — Settings.packageName() reads through to
    // whatever /set package last put there, so a change typed mid-session reaches the very
    // next /save (US-29).
    private final Supplier<String> packageName;

    SaveCommand(SnippetStore snippetStore, Consumer<Supplier<Outcome>> requestConfirmation,
            Supplier<String> packageName) {
        this.snippetStore = snippetStore;
        this.requestConfirmation = requestConfirmation;
        this.packageName = packageName;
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
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        boolean force = false;
        if (trimmed.equals("--force")) {
            force = true;
            trimmed = "";
        } else if (trimmed.endsWith(" --force")) {
            force = true;
            trimmed = trimmed.substring(0, trimmed.length() - " --force".length()).strip();
        }

        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/save requires a file path");
        }

        String[] tokens = trimmed.split("\\s+");
        Path path = Path.of(tokens[0]);

        List<Snippet> selected;
        if (tokens.length == 1) {
            selected = snippetStore.all().stream().filter(s -> s.status() == SnippetStatus.ACTIVE).toList();
        } else {
            List<Snippet> named = new ArrayList<>();
            for (int i = 1; i < tokens.length; i++) {
                Optional<Integer> id = parseId(tokens[i]);
                Optional<Snippet> snippet = id.flatMap(value -> snippetStore.byId(new SnippetId(value)))
                        .filter(s -> s.status() == SnippetStatus.ACTIVE);
                if (snippet.isEmpty()) {
                    return new Outcome.NoOp("no such snippet " + tokens[i]);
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
     * {@code named}, plus every other active snippet whose defined name is mentioned as a
     * whole word inside one of {@code named}'s own {@code verbatimSource} — one level only,
     * never followed transitively (`user-stories.adoc`'s own `US-29` amendment: the same
     * word-boundary technique {@code Shell.mentionsTypeName} already uses, not a DRL-AST
     * dependency graph).
     */
    private List<Snippet> withMentionedSnippets(List<Snippet> named) {
        Set<SnippetId> ids = new LinkedHashSet<>();
        for (Snippet snippet : named) {
            ids.add(snippet.id());
        }
        List<Snippet> active = snippetStore.all().stream().filter(s -> s.status() == SnippetStatus.ACTIVE).toList();
        for (Snippet snippet : named) {
            for (Snippet candidate : active) {
                if (!ids.contains(candidate.id()) && mentionsName(snippet.verbatimSource(), candidate.definedName())) {
                    ids.add(candidate.id());
                }
            }
        }
        return ids.stream().map(id -> snippetStore.byId(id).orElseThrow()).toList();
    }

    private static boolean mentionsName(String source, String name) {
        return Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(source).find();
    }

    private static Outcome writeAndReport(Path path, String content, int count) {
        Path parent = path.toAbsolutePath().getParent();
        if (!Files.isDirectory(parent)) {
            // Checked before ever touching the filesystem for real (P-10): otherwise the
            // reason reported would be Files.createTempFile's own failed attempt, naming a
            // temp file the user never asked about instead of the actual problem.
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
                    // Best effort only: the temp file was never the target path, so leaving
                    // it behind never breaks this story's own "no partial file" guarantee.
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
