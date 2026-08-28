package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kie.api.definition.type.FactType;
import org.kie.api.runtime.KieSession;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;
import dev.kierat.drlshell.memory.FactCodec;
import dev.kierat.drlshell.memory.FactHandleRegistry;

/**
 * The single entry point of the shell's core (solution-design.adoc D-7 — "the test seam").
 * Feed it one line, or one whole snippet, at a time; it returns the resulting {@link Outcome}
 * once a complete definition or command has been submitted, and {@link Optional#empty()}
 * while a multi-line snippet is still being buffered by {@link SnippetBuffer}.
 *
 * <p>Composes the earlier tasks in one direction only: classify ({@link InputClassifier}),
 * buffer while incomplete, then on completion resolve a resource path
 * ({@link ResourceNamer}), assemble its content ({@link PreambleBuilder}), submit it under
 * {@link RuleBase}'s two-phase commit, record success in {@link SnippetStore}, and map any
 * failure through {@link DiagnosticMapper}. Every branch returns an {@link Outcome}; none
 * throws for user input (task T8's own done-when) — a construct this shell does not yet
 * support becomes {@link Outcome.NoOp}, never an exception.
 *
 * <p>Only {@code DECLARE} and {@code RULE} snippets reach {@link RuleBase} so far —
 * {@link SnippetStore} has no install method for the rest yet (see {@link SnippetKind}'s
 * Javadoc), so a recognised but still-unsupported construct (a query, an import, a global) is
 * reported as a no-op rather than pretended into an outcome it cannot honestly produce.
 */
public final class Shell implements AutoCloseable {

    // [ \t]+, not \s+: the name must follow "declare" on the same line. A newline right after
    // "declare" (a nameless block, e.g. "declare\nend") must not let the terminating "end" —
    // or a field line's leading identifier — be mistaken for the type name (found via
    // ShellTest, where \s+ matched "end" itself as the "name").
    private static final Pattern DECLARE_NAME = Pattern.compile("\\bdeclare[ \\t]+([A-Za-z_][\\w.]*)");

    // Quoted form only (US-08 task T1). Same-line requirement as DECLARE_NAME, for the same
    // reason: a rule name is always written on the "rule" keyword's own line in every US-08
    // example.
    private static final Pattern RULE_NAME = Pattern.compile("\\brule[ \\t]+\"([^\"]*)\"");
    private static final Pattern LEADING_RULE_KEYWORD = Pattern.compile("^[ \\t]*\\brule\\b");
    private static final String ANONYMOUS_RULE_PREFIX = "$anon$";

    private final SnippetStore snippetStore = new SnippetStore();
    private final RuleBase ruleBase = new RuleBase();
    private final SnippetBuffer buffer = new SnippetBuffer();
    private final FactCodec factCodec = new FactCodec(ruleBase::factType, ruleBase::declaredTypeClassLoader);
    private final FactHandleRegistry factHandleRegistry = new FactHandleRegistry();
    private final CommandRegistry commandRegistry;

    public Shell() {
        // /insert (US-16 task T7) is this registry's first real entry, /facts (US-20 task
        // T5) its second — every other /command keeps returning today's "not implemented"
        // NoOp until its own story lands.
        this.commandRegistry = new CommandRegistry(List.of(
                new InsertCommand(factCodec, factHandleRegistry, ruleBase.session()),
                new FactsCommand(factHandleRegistry, factCodec, ruleBase.session(), ruleBase::factType)));
    }

    /** Test seam (US-16 task T2): inject a registry pre-populated with test doubles. */
    Shell(CommandRegistry commandRegistry) {
        this.commandRegistry = commandRegistry;
    }

    public Optional<Outcome> execute(String line) {
        return buffer.isPending() ? continueBuffering(line) : classifyFresh(line);
    }

    public FactType factType(String name) {
        return ruleBase.factType(name).orElse(null);
    }

    /**
     * The live {@code KieSession}, exposed for the same reason {@link #factType} is: until
     * {@code /insert} and {@code /fire} (US-16, US-21) exist as commands, a test needs a way
     * to insert a fact and fire the engine directly to observe a rule's effect (US-08 task
     * T9), the same seam T7's engine-level contract tests already use.
     */
    public KieSession session() {
        return ruleBase.session();
    }

    /** Whether a multi-line snippet is being buffered — lets a driver switch its prompt. */
    public boolean isPending() {
        return buffer.isPending();
    }

    @Override
    public void close() {
        ruleBase.close();
    }

    // --------------------------------------------------------------------------- classification

    private Optional<Outcome> classifyFresh(String line) {
        return switch (InputClassifier.classify(line)) {
            case InputClassifier.Classification.Command ignored -> Optional.of(handleCommand(line));
            case InputClassifier.Classification.Complete complete -> Optional.of(submit(complete.kind(), line));
            case InputClassifier.Classification.Incomplete incomplete -> {
                buffer.start(incomplete.kind(), line);
                yield Optional.empty();
            }
            case InputClassifier.Classification.Unknown ignored ->
                    Optional.of(new Outcome.NoOp("not a command or a recognised definition: " + line));
        };
    }

    private Optional<Outcome> continueBuffering(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            buffer.clear();
            return Optional.of(new Outcome.NoOp("Cancelled pending snippet."));
        }
        if (stripped.startsWith("/")) {
            return Optional.of(new Outcome.NoOp("Cannot process '" + stripped
                    + "' while a snippet is pending. Finish it, or use /cancel to discard it."));
        }

        buffer.append(line);
        return switch (InputClassifier.classify(buffer.contents())) {
            case InputClassifier.Classification.Incomplete ignored -> Optional.empty();
            case InputClassifier.Classification.Complete complete -> {
                String contents = buffer.contents();
                buffer.clear();
                yield Optional.of(submit(complete.kind(), contents));
            }
            // Command and Unknown cannot occur here: the buffer already starts with the
            // recognised leading keyword that put it in Incomplete state, and appending
            // never removes that head. Handled rather than assumed, per T8's own "execute
            // never throws" — a change to InputClassifier's rules would degrade, not crash.
            case InputClassifier.Classification.Command ignored -> {
                buffer.clear();
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
            case InputClassifier.Classification.Unknown ignored -> {
                buffer.clear();
                yield Optional.of(new Outcome.NoOp("could not complete the pending snippet"));
            }
        };
    }

    private Outcome handleCommand(String line) {
        String stripped = line.strip();
        if (stripped.equals("/cancel")) {
            return new Outcome.NoOp("Nothing to cancel.");
        }
        return commandName(stripped)
                .flatMap(commandRegistry::find)
                .map(command -> command.execute(argumentsOf(stripped)))
                .orElseGet(() -> new Outcome.NoOp("'" + stripped + "' is not implemented in this version."));
    }

    /** The token right after the leading {@code /}, up to the first space — {@code CommandRegistry}'s key. */
    private static Optional<String> commandName(String stripped) {
        if (stripped.length() < 2) {
            return Optional.empty();
        }
        String withoutSlash = stripped.substring(1);
        int spaceIndex = withoutSlash.indexOf(' ');
        return Optional.of(spaceIndex == -1 ? withoutSlash : withoutSlash.substring(0, spaceIndex));
    }

    /** Everything after the command name, unparsed (T2: no argument-parsing framework here). */
    private static String argumentsOf(String stripped) {
        int spaceIndex = stripped.indexOf(' ');
        return spaceIndex == -1 ? "" : stripped.substring(spaceIndex + 1).strip();
    }

    // ------------------------------------------------------------------------------- submission

    private Outcome submit(SnippetKind kind, String verbatimSource) {
        return switch (kind) {
            case DECLARE -> submitDeclaration(verbatimSource);
            case RULE -> submitRule(verbatimSource);
            default -> new Outcome.NoOp(kind + " is not supported yet");
        };
    }

    private Outcome submitDeclaration(String verbatimSource) {
        Optional<String> definedName = declaredName(verbatimSource);
        if (definedName.isEmpty()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    Optional.empty(), "cannot find a type name after 'declare'",
                    1, OptionalInt.empty(), "")));
        }

        PreambleBuilder.Preamble preamble = declarePreamble();
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName.get());
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ResourceNamer.path(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive);

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install =
                        snippetStore.installDeclaration(definedName.get(), verbatimSource, path);
                yield toOutcome(install, SnippetKind.DECLARE, definedName.get(),
                        fieldsOf(definedName.get()), previousActive);
            }
            case RuleBase.BuildResult.Rejected rejected ->
                    rejected(rejected, preamble.lineCount(), verbatimSource);
        };
    }

    /**
     * Mirrors {@link #submitDeclaration}: build the rule policy's preamble (task T4), resolve
     * whether this is a redefinition, submit under {@link RuleBase}'s two-phase commit, and
     * install on success. Differs only where a rule genuinely differs from a declaration — its
     * name may be absent from the user's own text, and it carries no fields.
     */
    private Outcome submitRule(String verbatimSource) {
        SnippetId candidateId = snippetStore.previewNextId();
        Optional<String> parsedName = ruleName(verbatimSource);
        String definedName = parsedName.orElseGet(
                () -> ANONYMOUS_RULE_PREFIX + candidateId.value());
        // The generated name is injected only into what RuleBase compiles, never into
        // Snippet.verbatimSource (C-9, D-1) — the user's own text is preserved byte for byte
        // regardless of whether a name had to be invented for it.
        String contentSource =
                parsedName.isPresent() ? verbatimSource : withGeneratedRuleName(verbatimSource, definedName);

        PreambleBuilder.Preamble preamble = rulePreamble();
        String content = preamble.text() + contentSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName);
        String path = ResourceNamer.path(candidateId);

        RuleBase.BuildResult result = build(path, content, previousActive);

        return switch (result) {
            case RuleBase.BuildResult.Success ignored -> {
                SnippetStore.InstallResult install =
                        snippetStore.installRule(definedName, verbatimSource, path);
                yield toOutcome(install, SnippetKind.RULE, definedName, List.of(), previousActive);
            }
            case RuleBase.BuildResult.Rejected rejected ->
                    rejected(rejected, preamble.lineCount(), verbatimSource);
        };
    }

    /** The two-phase commit itself (D-2): identical for every kind, per {@code RuleBase}'s own design. */
    private RuleBase.BuildResult build(String path, String content, Optional<Snippet> previousActive) {
        return previousActive.isPresent()
                ? ruleBase.replace(previousActive.get().resourcePath(), path, content)
                : ruleBase.add(path, content);
    }

    /** Whether this install is a fresh definition or a redefinition, per {@code SnippetStore}'s bookkeeping. */
    private Outcome toOutcome(SnippetStore.InstallResult install, SnippetKind kind, String definedName,
            List<Outcome.FieldSpec> fields, Optional<Snippet> previousActive) {
        return previousActive
                .map(prev -> (Outcome) new Outcome.Replaced(install.installed().id().value(),
                        prev.id().value(), kind, definedName, fields))
                .orElseGet(() -> new Outcome.Defined(
                        install.installed().id().value(), kind, definedName, fields));
    }

    private Outcome rejected(RuleBase.BuildResult.Rejected rejected, int preambleLineCount,
            String verbatimSource) {
        List<Outcome.Diagnostic> diagnostics = rejected.failures().stream()
                .map(failure -> DiagnosticMapper.map(failure, preambleLineCount, verbatimSource))
                .toList();
        return new Outcome.Rejected(diagnostics);
    }

    private List<Outcome.FieldSpec> fieldsOf(String definedName) {
        return ruleBase.factType(definedName)
                .map(type -> type.getFields().stream()
                        .map(field -> new Outcome.FieldSpec(field.getName(), field.getType().getSimpleName()))
                        .toList())
                .orElse(List.of());
    }

    private static Optional<String> declaredName(String verbatimSource) {
        Matcher matcher = DECLARE_NAME.matcher(verbatimSource);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /**
     * The quoted form only (US-08 task T1: no story exercises a bare rule name). An empty
     * quoted name (C-9: {@code rule ""} compiles, naming the rule {@code ""}) is treated the
     * same as no name at all — neither is a name any tooling could later resolve or display.
     */
    private static Optional<String> ruleName(String verbatimSource) {
        Matcher matcher = RULE_NAME.matcher(verbatimSource);
        if (!matcher.find() || matcher.group(1).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(matcher.group(1));
    }

    /**
     * Rewrites the buffer's own leading {@code rule} keyword to carry a generated name (C-9:
     * DRL rejects a rule with no name token at all, so one must be supplied before the
     * resource ever reaches the compiler). {@code verbatimSource} is guaranteed to start with
     * {@code rule} — {@link InputClassifier} would not have classified it {@code RULE}
     * otherwise — so the leading match always succeeds.
     */
    private static String withGeneratedRuleName(String verbatimSource, String generatedName) {
        Matcher matcher = LEADING_RULE_KEYWORD.matcher(verbatimSource);
        if (!matcher.find()) {
            throw new IllegalStateException(
                    "not a rule snippet, contradicting InputClassifier: " + verbatimSource);
        }
        return verbatimSource.substring(0, matcher.end()) + " \"" + generatedName + "\""
                + verbatimSource.substring(matcher.end());
    }

    // ------------------------------------------------------------------------- preamble policy

    /**
     * A declare resource's preamble (D-13): a one-time snapshot of imports, never rebuilt
     * once written — redeclaring a type is what changes it, not a later {@code /import}.
     * Kept as its own call site, never shared with {@link #rulePreamble}, so the two
     * policies can diverge the moment `US-06`/`US-11` give them something to diverge on
     * (US-08 task T4).
     */
    private PreambleBuilder.Preamble declarePreamble() {
        return PreambleBuilder.build(List.of(), List.of());
    }

    /**
     * A rule resource's preamble (C-1): every active import and global, rebuilt whenever
     * either changes, since a rule's consequence cannot see a global declared in a sibling
     * resource. Identical to {@link #declarePreamble} in value until `US-06`/`US-11` exist —
     * deliberately not identical in code path, so that day does not require revisiting this
     * one (US-08 task T4). Called by {@code submitRule} (task T5).
     */
    private PreambleBuilder.Preamble rulePreamble() {
        return PreambleBuilder.build(List.of(), List.of());
    }
}
