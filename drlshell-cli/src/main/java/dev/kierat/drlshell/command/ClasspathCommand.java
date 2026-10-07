package dev.kierat.drlshell.command;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;

/**
 * {@code /classpath [add <path> | remove <path> [--force]]}: the one command that can change what
 * the session is able to compile against.
 *
 * <h2>Try, then append - and why it cannot be the other way round</h2>
 *
 * The session classloader is append-only, and that has a cost. An appended entry can stop
 * resources that had <em>already built</em> from compiling - a rival class sharing a declared
 * type's binary name is enough - and it cannot be withdrawn. The live session survives the
 * append itself; every subsequent submission is what fails, blaming resources the author never
 * touched.
 *
 * <p>So this never appends first. It builds the current snippet set against a throwaway
 * classloader carrying the candidate entry, and appends only if that build is clean. A breaking
 * entry is named, refused, and nothing changes. No other ordering can deliver that for an
 * irreversible operation. An author who wants the entry regardless can reset the session, which
 * is the escape hatch a rejection points to.
 *
 * <p>Two alternatives were considered and rejected: appending unconditionally and quarantining
 * the casualties under a fourth snippet status, or swapping the whole session onto a new
 * classloader on every append.
 *
 * <h2>Removal is not the opposite of an add</h2>
 *
 * An entry cannot be withdrawn from the live classloader at all, so {@code remove} (US-52)
 * replaces the whole rule-base generation: a fresh loader carrying every other entry, a fresh
 * rule base, every current resource replayed into it under its own path so no snippet id moves.
 *
 * <p>That has a price the author has to authorise, because the engine leaves no third option: a
 * rebuild regenerates every declared type's class ({@code C-14}), so every live fact stops
 * matching - <em>silently</em> ({@code C-3}). Facts are therefore listed and confirmed before
 * the swap, the way {@code /drop} already lists what a dropped type costs, and their values are
 * read while the old rule base is still standing ({@code C-16}). An assigned global value goes
 * the same way and is reported for the same reason.
 *
 * <p>The same try-then-act ordering as an add, for the same reason: the narrower classpath is
 * proved against every current resource in a candidate rule base first, and a refusal touches
 * nothing. {@code --force} authorises losing facts; it never authorises breaking a definition.
 */
public final class ClasspathCommand implements ShellCommand {

    // A Supplier, never the RuleBase itself - a rule base captured at construction is the one
    // /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;
    private final Supplier<List<Outcome.FactRow>> allFactRows;
    private final Supplier<List<String>> globalsHoldingAValue;
    private final Predicate<Path> removeEntry;
    private final Consumer<Supplier<Outcome>> requestConfirmation;

    ClasspathCommand(Shell shell) {
        this.ruleBaseSupplier = shell::ruleBase;
        this.inspector = shell.ruleBaseInspector();
        this.snippetStore = shell.snippetStore();
        this.allFactRows = shell::allFactRows;
        this.globalsHoldingAValue = shell::globalsHoldingAValue;
        this.removeEntry = shell::removeClasspathEntry;
        this.requestConfirmation = shell::requestConfirmation;
    }

    @Override
    public String name() {
        return "classpath";
    }

    @Override
    public String syntax() {
        return "/classpath [add <path> | remove <path> [--force]]";
    }

    @Override
    public String help() {
        return "Show the session classpath, or add or remove a directory or JAR of compiled classes.";
    }

    @Override
    public String topic() {
        return "Session Lifecycle";
    }

    @Override
    public String example() {
        return "/classpath add ./target/classes";
    }

    @Override
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.ClasspathListed(ruleBase().classLoader().entries());
        }
        if (trimmed.equals("add") || trimmed.equals("remove")) {
            return new Outcome.NoOp("/classpath " + trimmed + " needs a path - " + example());
        }
        if (trimmed.startsWith("add ")) {
            return add(trimmed.substring("add ".length()).strip());
        }
        if (trimmed.startsWith("remove ")) {
            return remove(trimmed.substring("remove ".length()).strip());
        }
        // Name what was given rather than guess what was meant.
        return new Outcome.NoOp("'" + trimmed + "' is not a recognized /classpath argument - "
                + "expected nothing, 'add <path>', or 'remove <path> [--force]'");
    }

    /**
     * The same {@code --force} parse {@code DropCommand} performs, in both the positions its own
     * advertised syntax allows.
     */
    private Outcome remove(String rawArguments) {
        String trimmed = rawArguments;
        boolean force = false;
        if (trimmed.startsWith("--force")) {
            force = true;
            trimmed = trimmed.substring("--force".length()).strip();
        } else if (trimmed.endsWith(" --force")) {
            force = true;
            trimmed = trimmed.substring(0, trimmed.length() - " --force".length()).strip();
        }
        if (trimmed.isEmpty()) {
            return new Outcome.NoOp("/classpath remove needs a path - /classpath remove ./target/classes");
        }

        Path entry;
        try {
            entry = Path.of(trimmed).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return new Outcome.ClasspathRemovalRefused(trimmed, "not a usable path", List.of());
        }
        if (!ruleBase().classLoader().contains(entry)) {
            return new Outcome.ClasspathRemovalRefused(
                    entry.toString(), "not on the session classpath", List.of());
        }

        // Nothing below this line touches the live session unless the narrower classpath was
        // proved harmless first. A refusal must leave the entry, the definitions and working
        // memory exactly as they were, which is what building against a candidate - no
        // container, nothing promoted - is for.
        try (URLClassLoader candidate = ruleBase().classLoader().without(entry)) {
            RuleBase.BuildResult probe = ruleBase().probeWith(candidate);
            if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return new Outcome.ClasspathRemovalRefused(entry.toString(),
                        "definitions in this session need it",
                        brokenSnippets(failures));
            }
        } catch (IOException e) {
            return new Outcome.ClasspathRemovalRefused(
                    entry.toString(), "could not be examined: " + e.getMessage(), List.of());
        }

        // Read while the old rule base still stands, and read again inside the deferred action
        // for the same reason - what is shown at the prompt is what will be lost, and between
        // the question and the answer the author may have inserted or retracted facts.
        List<Outcome.FactRow> facts = allFactRows.get();
        if (facts.isEmpty() || force) {
            return finishRemoval(entry);
        }
        requestConfirmation.accept(() -> finishRemoval(entry));
        return new Outcome.ConfirmationRequired("remove classpath entry " + entry, facts);
    }

    private Outcome finishRemoval(Path entry) {
        List<Outcome.FactRow> retracted = allFactRows.get();
        List<String> lostGlobals = globalsHoldingAValue.get();

        if (!removeEntry.test(entry)) {
            // C-26's own shape reaching a caller: the probe passed and the replay still would
            // not build, so nothing was swapped and the session is the one that was already
            // working. Reported rather than swallowed - the author asked for something that did
            // not happen.
            return new Outcome.ClasspathRemovalRefused(entry.toString(),
                    "the session could not be rebuilt without it", List.of());
        }
        return new Outcome.ClasspathRemoved(entry.toString(), retracted, lostGlobals,
                inspector.rules().size(), inspector.counts().queries());
    }

    /**
     * Adds several entries as one batch, for startup's {@code --classpath}: every entry
     * validated first, one probe over the whole candidate, then every entry appended - or
     * nothing at all. Reached only from startup composition, never from a typed line, so
     * {@code /classpath add} keeps taking exactly one path.
     *
     * <p>Each refused entry is named with the reason {@link #add} would give it; a path
     * repeated within the batch counts as already present, since appending it twice would do
     * nothing the first did not. A rejected probe is not bisected to find the guilty entry: the
     * session is empty at startup, so there is nothing for an entry to break, and the caller
     * ends the process on any refusal.
     */
    public Outcome addAll(List<Path> requested) {
        List<Path> entries = new ArrayList<>();
        List<Outcome.EntryRefusal> refusals = new ArrayList<>();
        for (Path raw : requested) {
            Path entry = raw.toAbsolutePath().normalize();
            if (!Files.exists(entry)) {
                refusals.add(new Outcome.EntryRefusal(entry.toString(), "no such path"));
            } else if (ruleBase().classLoader().contains(entry) || entries.contains(entry)) {
                refusals.add(new Outcome.EntryRefusal(entry.toString(), "already on the session classpath"));
            } else {
                entries.add(entry);
            }
        }
        if (!refusals.isEmpty()) {
            return new Outcome.ClasspathBatchRejected(refusals, List.of());
        }

        // The same discipline as add: nothing below touches the live classloader unless the
        // candidate build came back clean, only here the candidate carries every entry.
        try (URLClassLoader candidate = ruleBase().classLoader().withCandidates(entries)) {
            RuleBase.BuildResult probe = ruleBase().probeWith(candidate);
            if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return new Outcome.ClasspathBatchRejected(List.of(), brokenSnippets(failures));
            }
        } catch (IOException e) {
            return new Outcome.ClasspathBatchRejected(List.of(new Outcome.EntryRefusal(
                    "the classpath entries", "could not be examined: " + e.getMessage())), List.of());
        }

        entries.forEach(ruleBase().classLoader()::append);
        return new Outcome.ClasspathBatchExtended(entries.stream().map(Path::toString).toList(),
                inspector.rules().size(), inspector.counts().queries(), ruleBase().session().getFactCount());
    }

    private Outcome add(String rawPath) {
        Path entry;
        try {
            entry = Path.of(rawPath).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return new Outcome.ClasspathRejected(rawPath, "not a usable path", List.of());
        }
        if (!Files.exists(entry)) {
            return new Outcome.ClasspathRejected(entry.toString(), "no such path", List.of());
        }
        if (ruleBase().classLoader().contains(entry)) {
            return new Outcome.ClasspathRejected(
                    entry.toString(), "already on the session classpath", List.of());
        }

        // The whole point of this class's design. Nothing below this line touches the live
        // classloader unless the candidate build came back clean.
        try (URLClassLoader candidate = ruleBase().classLoader().withCandidate(entry)) {
            RuleBase.BuildResult probe = ruleBase().probeWith(candidate);
            if (probe instanceof RuleBase.BuildResult.Rejected(var failures)) {
                return new Outcome.ClasspathRejected(entry.toString(),
                        "it stops definitions in this session from compiling",
                        brokenSnippets(failures));
            }
        } catch (IOException e) {
            // Closing a classloader that was only ever read from. Nothing was appended, so the
            // session is untouched either way; report it rather than swallow it.
            return new Outcome.ClasspathRejected(
                    entry.toString(), "could not be examined: " + e.getMessage(), List.of());
        }

        ruleBase().classLoader().append(entry);
        return new Outcome.ClasspathExtended(entry.toString(), inspector.rules().size(),
                inspector.counts().queries(), ruleBase().session().getFactCount());
    }

    /**
     * Groups the candidate build's failures by the snippet they were reported against, keeping
     * every message: one resource routinely draws several, and the first is not reliably the one
     * that explains the clash. Order is first-reported order, which for a whole-project build
     * follows the resources themselves.
     *
     * <p>A failure whose path this shell never wrote keeps its raw path as its name and gets no
     * id, rather than being dropped or given a manufactured one.
     */
    private List<Outcome.BrokenSnippet> brokenSnippets(List<RuleBase.BuildFailure> failures) {
        Map<String, List<String>> reasonsByPath = new LinkedHashMap<>();
        // A failure's own snippetId, resolved once by RuleBase at construction (M16's own
        // T-7) - never re-derived from the path here, since every failure sharing a path
        // shares the same id.
        Map<String, Integer> snippetIdByPath = new LinkedHashMap<>();
        for (RuleBase.BuildFailure failure : failures) {
            reasonsByPath.computeIfAbsent(failure.path(), path -> new ArrayList<>())
                    .add(failure.message());
            snippetIdByPath.putIfAbsent(failure.path(), failure.snippetId());
        }

        List<Outcome.BrokenSnippet> broken = new ArrayList<>();
        reasonsByPath.forEach((path, reasons) -> {
            Optional<SnippetId> id = Optional.ofNullable(snippetIdByPath.get(path)).map(SnippetId::new);
            Optional<Snippet> snippet = id.flatMap(snippetStore::byId);
            broken.add(new Outcome.BrokenSnippet(
                    id.map(SnippetId::value).orElse(null),
                    snippet.map(Snippet::definedName).orElse(path),
                    List.copyOf(reasons)));
        });
        return broken;
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
