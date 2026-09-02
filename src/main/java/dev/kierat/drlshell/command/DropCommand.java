package dev.kierat.drlshell.command;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.Shell;
import dev.kierat.drlshell.definitions.ResourceNamer;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.definitions.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * {@code /drop <id> | <kind> <name> [--force]}: removes a rule, query, function, import or
 * declared type, retracting its facts first if any exist.
 *
 * <p>A type's fields are always read (via {@code factsOfType}) <em>before</em> {@code RuleBase}
 * is ever asked to remove anything: removing a declared type makes its fields unreadable the
 * instant the removal succeeds, so rendering has to happen first regardless of whether a
 * confirmation is asked. The retraction itself, given the already-rendered rows, happens only
 * <em>after</em> a successful removal ({@code retractByIds}, no re-render) - the opposite
 * ordering from a type <em>redefinition</em>, which must retract before replacing.
 *
 * <p>A dependent rule is never cascaded past: {@code RuleBase.remove}'s own rejection, with its
 * own automatic rollback, <em>is</em> the dependency check this command relies on - asked fresh
 * on every attempt, never precomputed into a graph this project does not otherwise need.
 */
final class DropCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    // A Supplier, never the RuleBase itself - a rule base captured at construction would be the
    // one /reset had thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Function<String, List<Outcome.FactRow>> factsOfType;
    private final Consumer<List<Integer>> retractByIds;
    private final Consumer<Supplier<Outcome>> requestConfirmation;
    // post-M8 review S5: a global's own dependency check cannot be RuleBase.remove's ordinary
    // rejection (a rule depends on the global's embedded preamble copy, D-3, never its own
    // resource) - Shell.dropGlobal is the dedicated batch this kind needs instead.
    private final Function<Snippet, Outcome> dropGlobal;

    DropCommand(Shell shell) {
        this.snippetStore = shell.snippetStore();
        this.ruleBaseSupplier = shell::ruleBase;
        this.factsOfType = shell::factsOfType;
        this.retractByIds = shell::retractByIds;
        this.requestConfirmation = shell::requestConfirmation;
        this.dropGlobal = shell::dropGlobal;
    }

    @Override
    public String name() {
        return "drop";
    }

    @Override
    public String syntax() {
        return "/drop <id> | <kind> <name> [--force]";
    }

    @Override
    public String help() {
        return "Remove a rule or declared type, retracting its facts first if any exist.";
    }

    @Override
    public String topic() {
        return "Introspection and Persistence";
    }

    @Override
    public String example() {
        return "/drop 4";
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
            return new Outcome.NoOp("/drop requires a snippet id or <kind> <name>");
        }

        Optional<Snippet> target = resolve(trimmed);
        if (target.isEmpty()) {
            return new Outcome.DropRefused(trimmed, "no such snippet");
        }

        Snippet snippet = target.get();
        if (snippet.kind() == SnippetKind.GLOBAL) {
            return dropGlobal.apply(snippet);
        }
        if (snippet.kind() != SnippetKind.DECLARE) {
            return finishDrop(snippet, List.of());
        }

        List<Outcome.FactRow> rows = factsOfType.apply(snippet.definedName());
        if (rows.isEmpty() || force) {
            return finishDrop(snippet, rows);
        }

        requestConfirmation.accept(() -> finishDrop(snippet, rows));
        return new Outcome.ConfirmationRequired("drop type \"" + snippet.definedName() + "\"", rows);
    }

    private Optional<Snippet> resolve(String spec) {
        Optional<Integer> id = parseId(spec);
        if (id.isPresent()) {
            return snippetStore.byId(new SnippetId(id.get()))
                    .filter(s -> s.status() == SnippetStatus.ACTIVE);
        }

        int spaceIndex = spec.indexOf(' ');
        if (spaceIndex == -1) {
            return Optional.empty();
        }
        Optional<SnippetKind> kind = SnippetKind.fromLabel(spec.substring(0, spaceIndex));
        if (kind.isEmpty()) {
            return Optional.empty();
        }
        String name = unquote(spec.substring(spaceIndex + 1).strip());
        // Scoped to kind's own name space (post-M11 review V1), never a global lookup then a
        // kind filter: activeByName used to answer with whichever kind was installed first
        // under this name, so `/drop function Foo` reported "no such snippet" whenever a rule,
        // query or type named Foo had been installed before it.
        return snippetStore.activeByName(kind.get(), name);
    }

    private static String unquote(String text) {
        return text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")
                ? text.substring(1, text.length() - 1)
                : text;
    }

    private static Optional<Integer> parseId(String text) {
        try {
            int value = Integer.parseInt(text);
            return value < 1 ? Optional.empty() : Optional.of(value);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private Outcome finishDrop(Snippet snippet, List<Outcome.FactRow> rows) {
        RuleBase.BuildResult result = ruleBase().remove(snippet.resourcePath());
        return switch (result) {
            case RuleBase.BuildResult.Rejected(List<RuleBase.BuildFailure> failures) ->
                    new Outcome.DropRefused(snippet.definedName(), describeDependency(failures));
            case RuleBase.BuildResult.Success ignored -> {
                snippetStore.drop(snippet.id());
                retractByIds.accept(rows.stream().map(Outcome.FactRow::handleId).toList());
                yield new Outcome.Dropped(snippet.id().value(), snippet.kind(), snippet.definedName(), rows);
            }
        };
    }

    private String describeDependency(List<RuleBase.BuildFailure> failures) {
        Set<String> dependents = new LinkedHashSet<>();
        for (RuleBase.BuildFailure failure : failures) {
            ResourceNamer.idFor(failure.path())
                    .flatMap(snippetStore::byId)
                    .ifPresent(dependent -> dependents.add(
                            dependent.kind().label() + " \"" + dependent.definedName()
                                    + "\" (snippet " + dependent.id().value() + ")"));
        }
        if (dependents.isEmpty()) {
            // Defensive depth, not a reachable path in practice - the engine's own rejection
            // always names the resource that failed to compile.
            return "still referenced elsewhere - drop the dependent first";
        }
        List<String> ordered = new ArrayList<>(dependents);
        String joined = String.join(", ", ordered);
        return joined + (ordered.size() == 1 ? " uses it" : " use it") + " - drop "
                + (ordered.size() == 1 ? "it" : "them") + " first";
    }

    /** The live rule base, resolved afresh at every use. */
    private RuleBase ruleBase() {
        return ruleBaseSupplier.get();
    }
}
