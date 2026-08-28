package dev.kierat.drlshell;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kie.api.definition.type.FactType;

import dev.kierat.drlshell.definitions.DiagnosticMapper;
import dev.kierat.drlshell.definitions.PreambleBuilder;
import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;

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
 * <p>Only {@code DECLARE} snippets reach {@link RuleBase} today — {@link SnippetStore} has no
 * install method for the others yet (see {@link SnippetKind}'s Javadoc), so a recognised but
 * unsupported construct (a rule, a query, an import, a global) is reported as a no-op rather
 * than pretended into an outcome it cannot honestly produce.
 */
public final class Shell implements AutoCloseable {

    // [ \t]+, not \s+: the name must follow "declare" on the same line. A newline right after
    // "declare" (a nameless block, e.g. "declare\nend") must not let the terminating "end" —
    // or a field line's leading identifier — be mistaken for the type name (found via
    // ShellTest, where \s+ matched "end" itself as the "name").
    private static final Pattern DECLARE_NAME = Pattern.compile("\\bdeclare[ \\t]+([A-Za-z_][\\w.]*)");

    private final SnippetStore snippetStore = new SnippetStore();
    private final RuleBase ruleBase = new RuleBase();
    private final SnippetBuffer buffer = new SnippetBuffer();

    public Shell() {
    }

    public Optional<Outcome> execute(String line) {
        return buffer.isPending() ? continueBuffering(line) : classifyFresh(line);
    }

    public FactType factType(String name) {
        return ruleBase.factType(name).orElse(null);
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
        return new Outcome.NoOp("'" + stripped + "' is not implemented in this version.");
    }

    // ------------------------------------------------------------------------------- submission

    private Outcome submit(SnippetKind kind, String verbatimSource) {
        if (kind != SnippetKind.DECLARE) {
            return new Outcome.NoOp(kind + " is not supported yet");
        }
        return submitDeclaration(verbatimSource);
    }

    private Outcome submitDeclaration(String verbatimSource) {
        Optional<String> definedName = declaredName(verbatimSource);
        if (definedName.isEmpty()) {
            return new Outcome.Rejected(List.of(new Outcome.Diagnostic(
                    Optional.empty(), "cannot find a type name after 'declare'",
                    1, OptionalInt.empty(), "")));
        }

        PreambleBuilder.Preamble preamble = PreambleBuilder.build(List.of(), List.of());
        String content = preamble.text() + verbatimSource;

        Optional<Snippet> previousActive = snippetStore.activeByName(definedName.get());
        SnippetId candidateId = snippetStore.previewNextId();
        String path = ResourceNamer.path(candidateId);

        RuleBase.BuildResult result = previousActive.isPresent()
                ? ruleBase.replace(previousActive.get().resourcePath(), path, content)
                : ruleBase.add(path, content);

        return switch (result) {
            case RuleBase.BuildResult.Success ignored ->
                    installed(definedName.get(), verbatimSource, path, previousActive);
            case RuleBase.BuildResult.Rejected rejected ->
                    rejected(rejected, preamble.lineCount(), verbatimSource);
        };
    }

    private Outcome installed(String definedName, String verbatimSource, String path,
            Optional<Snippet> previousActive) {
        SnippetStore.InstallResult install =
                snippetStore.installDeclaration(definedName, verbatimSource, path);
        List<Outcome.FieldSpec> fields = fieldsOf(definedName);

        return previousActive
                .map(prev -> (Outcome) new Outcome.Replaced(install.installed().id().value(),
                        prev.id().value(), definedName, fields))
                .orElseGet(() -> new Outcome.Defined(install.installed().id().value(), definedName, fields));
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
}
