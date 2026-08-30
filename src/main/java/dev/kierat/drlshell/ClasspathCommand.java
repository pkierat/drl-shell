package dev.kierat.drlshell;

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
import java.util.OptionalInt;
import java.util.function.Supplier;

import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.engine.RuleBaseInspector;

/**
 * {@code /classpath [add <path>]} (US-04): the registry's thirteenth entry, and the first
 * command that can extend what the session is able to compile against at all.
 *
 * <h2>Try, then append — and why it cannot be the other way round</h2>
 *
 * {@code D-11}'s session classloader is append-only, and {@code C-18} is the cost that design
 * did not originally know it had: an appended entry can stop resources that had <em>already
 * built</em> from compiling — a rival class sharing a declared type's binary name is enough —
 * and it cannot be withdrawn. The live session survives the append itself; it is every
 * subsequent submission that fails, blaming resources the author never touched.
 *
 * <p>So this command never appends first. It builds the current snippet set against a
 * throwaway classloader carrying the candidate entry ({@link RuleBase#probeWith}), and
 * appends only if that build is clean. A breaking entry is named, refused, and nothing
 * changes — {@code P-6} in full, which no other ordering can deliver for an irreversible
 * operation. The author who wants the entry regardless starts a fresh session, which is the
 * escape hatch {@code D-11} already documents; the refusal says so.
 *
 * <p>The alternative designs — append then quarantine the casualties under a fourth
 * {@code SnippetStatus}, or swap the whole session onto a new classloader — are recorded in
 * {@code docs/tasks/M4/us-04.adoc}, with why neither was built.
 */
final class ClasspathCommand implements ShellCommand {

    // D-22: a Supplier, never the RuleBase itself — a rule base captured at construction is the
    // one /reset would have thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final RuleBaseInspector inspector;
    private final SnippetStore snippetStore;

    ClasspathCommand(Supplier<RuleBase> ruleBase, RuleBaseInspector inspector, SnippetStore snippetStore) {
        this.ruleBaseSupplier = ruleBase;
        this.inspector = inspector;
        this.snippetStore = snippetStore;
    }

    @Override
    public String name() {
        return "classpath";
    }

    @Override
    public String syntax() {
        return "/classpath [add <path>]";
    }

    @Override
    public String help() {
        return "Show the session classpath, or add a directory or JAR of compiled classes to it.";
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
    public Outcome execute(String arguments) {
        String trimmed = arguments.strip();
        if (trimmed.isEmpty()) {
            return new Outcome.ClasspathListed(ruleBase().classLoader().entries());
        }
        if (trimmed.equals("add")) {
            return new Outcome.NoOp("/classpath add needs a path — " + example());
        }
        if (trimmed.startsWith("add ")) {
            return add(trimmed.substring("add ".length()).strip());
        }
        // The same shape ListCommand's own unrecognized-argument branch uses: name what was
        // given rather than guess what was meant.
        return new Outcome.NoOp("'" + trimmed + "' is not a recognized /classpath argument — "
                + "expected nothing, or 'add <path>'");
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

        // C-18: the whole point of this story's design. Nothing below this line touches the
        // live classloader unless the candidate build came back clean.
        try (URLClassLoader candidate = ruleBase().classLoader().withCandidate(entry)) {
            RuleBase.BuildResult probe = ruleBase().probeWith(candidate);
            if (probe instanceof RuleBase.BuildResult.Rejected rejected) {
                return new Outcome.ClasspathRejected(entry.toString(),
                        "it stops definitions in this session from compiling",
                        brokenSnippets(rejected.failures()));
            }
        } catch (IOException e) {
            // Closing a classloader that was only ever read from. Nothing was appended, so
            // the session is untouched either way; report it rather than swallow it (P-10).
            return new Outcome.ClasspathRejected(
                    entry.toString(), "could not be examined: " + e.getMessage(), List.of());
        }

        ruleBase().classLoader().append(entry);
        return new Outcome.ClasspathExtended(entry.toString(), inspector.rules().size(),
                inspector.counts().queries(), ruleBase().session().getFactCount());
    }

    /**
     * Groups the candidate build's failures by the snippet they were reported against, keeping
     * every message: one resource routinely draws several, and the first is not reliably the
     * one that explains the clash. Order is first-failure-reported order, which for a
     * whole-project {@code buildAll()} follows the resources themselves.
     *
     * <p>A failure whose path this shell never wrote keeps its raw path as its name and no id,
     * rather than being dropped or given a manufactured one (P-10).
     */
    private List<Outcome.BrokenSnippet> brokenSnippets(List<RuleBase.BuildFailure> failures) {
        Map<String, List<String>> reasonsByPath = new LinkedHashMap<>();
        for (RuleBase.BuildFailure failure : failures) {
            reasonsByPath.computeIfAbsent(failure.path(), path -> new ArrayList<>())
                    .add(failure.message());
        }

        List<Outcome.BrokenSnippet> broken = new ArrayList<>();
        reasonsByPath.forEach((path, reasons) -> {
            Optional<SnippetId> id = ResourceNamer.idFor(path);
            Optional<Snippet> snippet = id.flatMap(snippetStore::byId);
            broken.add(new Outcome.BrokenSnippet(
                    id.map(value -> OptionalInt.of(value.value())).orElseGet(OptionalInt::empty),
                    snippet.map(Snippet::definedName).orElse(path),
                    List.copyOf(reasons)));
        });
        return broken;
    }

    /** The live rule base, resolved afresh at every use — D-22. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
