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
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.SnippetId;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.SnippetStore;
import dev.kierat.drlshell.engine.RuleBase;

/**
 * {@code /drop <id> | <kind> <name> [--force]}: removes a rule, query, function, import or
 * declared type, retracting its facts first if any exist.
 *
 * <p>A type's fields are always read <em>before</em> the rule base is asked to remove anything.
 * Removing a declared type makes its fields unreadable the instant the removal succeeds, so
 * rendering has to happen first, whether or not a confirmation is asked. The retraction itself
 * happens only <em>after</em> a successful removal, against the already-rendered rows. That is
 * the opposite ordering from a type redefinition, which must retract before replacing.
 *
 * <p>A dependent is never cascaded past. The rule base's own rejection, with its own automatic
 * rollback, <em>is</em> the dependency check - asked fresh on every attempt, never precomputed
 * into a graph this project does not otherwise need.
 */
final class DropCommand implements ShellCommand {

    private final SnippetStore snippetStore;
    // A Supplier, never the RuleBase itself - a rule base captured at construction would be the
    // one /reset had thrown away.
    private final Supplier<RuleBase> ruleBaseSupplier;
    private final Function<String, List<Outcome.FactRow>> factsOfType;
    private final Consumer<List<Integer>> retractByIds;
    private final Consumer<Supplier<Outcome>> requestConfirmation;
    // A global needs its own drop path. The rule base's rejection cannot serve as its
    // dependency check, because a rule depends on the copy of the declaration embedded in its
    // own preamble rather than on the global's resource.
    private final Function<Snippet, Outcome> dropGlobal;
    // US-56: the one decision point (ConfirmationGate) reads these two, never Settings directly.
    private final Supplier<Boolean> hasLocalContent;
    private final Supplier<String> askPolicy;

    DropCommand(Shell shell) {
        this.snippetStore = shell.snippetStore();
        this.ruleBaseSupplier = shell::ruleBase;
        this.factsOfType = shell::factsOfType;
        this.retractByIds = shell::retractByIds;
        this.requestConfirmation = shell::requestConfirmation;
        this.dropGlobal = shell::dropGlobal;
        this.hasLocalContent = shell::hasLocalContent;
        this.askPolicy = shell::askPolicy;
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
    public boolean needsLocalContent() {
        return true;
    }

    @Override
    public Outcome execute(String arguments) {
        ForceFlag.Stripped stripped = ForceFlag.strip(arguments.strip());
        String trimmed = stripped.remaining();
        boolean force = stripped.forced();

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
            return askThenDrop(snippet, List.of(), force,
                    "drop " + snippet.kind().label() + " \"" + snippet.definedName() + "\"");
        }

        List<Outcome.FactRow> rows = factsOfType.apply(snippet.definedName());
        return askThenDrop(snippet, rows, force, "drop type \"" + snippet.definedName() + "\"");
    }

    /**
     * {@code US-56}'s {@code d-ask-where}: {@code /drop} composes its own reason to ask (live
     * facts a {@code DECLARE} removal would retract) with the standing policy, through the one
     * decision point every mutating command calls - it never reads the policy itself. A rule,
     * query, function or import removal has no facts of its own, so its own reason is always
     * {@code false}; only the policy can still ask about it.
     */
    private Outcome askThenDrop(Snippet snippet, List<Outcome.FactRow> rows, boolean force, String action) {
        boolean ownReason = !rows.isEmpty();
        if (!ConfirmationGate.shouldAsk(ConfirmationGate.parse(askPolicy.get()), hasLocalContent.get(),
                force, ownReason)) {
            return finishDrop(snippet, rows);
        }
        requestConfirmation.accept(() -> finishDrop(snippet, rows));
        return new Outcome.ConfirmationRequired(action, rows);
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
        // Scoped to the kind's own name space, never a global lookup followed by a kind filter.
        // An unscoped lookup answers with whichever kind was installed first under this name, so
        // `/drop function Foo` would report "no such snippet" whenever a rule, query or type
        // named Foo had been installed before it.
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
            Optional.ofNullable(failure.snippetId()).map(SnippetId::new)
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
