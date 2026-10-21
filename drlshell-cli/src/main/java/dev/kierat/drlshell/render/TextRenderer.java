package dev.kierat.drlshell.render;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.Outcome;
import dev.kierat.drlshell.SessionId;
import dev.kierat.drlshell.spi.Connector;

/**
 * Turns an {@link Outcome} into the text a terminal shows, and nothing else: no stream is
 * written here - {@code Shell.execute} returns data, never text. Matched by an exhaustive
 * {@code switch} over the sealed {@link Outcome} hierarchy, so a later outcome case cannot be
 * added without this renderer being revisited.
 *
 * <p>{@link Options#colorEnabled} and {@link Options#quiet} are passed in rather than read
 * from the environment - deciding whether a stream is a terminal, or whether {@code NO_COLOR}
 * is set, is the {@code io} layer's job, not this pure layer's.
 *
 * <p>Returns {@link Optional#empty()} for a confirmation suppressed by {@code --quiet}. A
 * {@code Rejected} outcome is never suppressed - {@code --quiet} must leave errors alone.
 */
public final class TextRenderer {

    /**
     * The gap, in spaces, between two adjacent {@code /facts} table columns: each column is
     * padded to the widest value it holds (header included) plus this many spaces. Different
     * column pairs may call for slightly different gaps to look perfectly even; this uses one
     * constant for all of them rather than a special case per column, even where that renders
     * a gap one space narrower than an ideal, uneven spacing would.
     */
    private static final int COLUMN_GAP = 3;

    /**
     * Fallback table width when the real terminal reports none - a dumb terminal, or output
     * piped to a file. {@code DrlShell} reads {@code Terminal.getWidth()} and falls back to
     * this constant rather than this pure renderer ever touching a {@code Terminal} itself.
     */
    public static final int DEFAULT_TABLE_WIDTH = 80;

    private static final String ELLIPSIS = "...";

    private static final String RED = "\u001B[31m";
    private static final String YELLOW = "\u001B[33m";
    private static final String CYAN = "\u001B[36m";
    private static final String RESET = "\u001B[0m";

    private TextRenderer() {
    }

    public static Optional<String> render(Outcome outcome, Options options) {
        return switch (outcome) {
            case Outcome.Defined defined -> confirmation(options, defined(defined));
            case Outcome.Replaced replaced -> confirmation(options, replaced(replaced));
            // The inner Defined/Replaced renders exactly as it would on its own, plus one line
            // stating the re-fire cost a new agenda group makes unavoidable - never hidden
            // behind --quiet, since a re-fired consequence is a real behavioral surprise, not
            // a confirmation.
            case Outcome.WorkingMemoryRefreshed workingMemoryRefreshed -> Optional.of(workingMemoryRefreshed(workingMemoryRefreshed, options));
            case Outcome.Rejected rejected -> Optional.of(rejected(rejected, options));
            // The execute path's own backstop - always rendered, never suppressed, the same
            // treatment every other failure-shaped outcome gets.
            case Outcome.InternalError error -> Optional.of(internalError(error, options));
            // An error, never suppressed by --quiet - a process boundary failing is exactly as
            // real as a rejected submission: a dropped connection is reported,
            // not swallowed").
            case Outcome.EngineUnavailable unavailable ->
                    Optional.of(asError("the engine could not be reached - " + unavailable.message(), options));
            case Outcome.IncompatibleEngine incompatible -> Optional.of(asError(
                    "this connector was built for a different version of the shell - " + incompatible.message(),
                    options));
            // An error, never suppressed - a real, bounded wait that still failed, not the
            // command hanging and not an internal error.
            case Outcome.EngineIdle idle -> Optional.of(asError(
                    "the service is idle - " + idle.message(), options));
            // An error, never suppressed - a discarded local session and "the server restarted"
            // remotely, the same failure reported the same way, never as an ordinary retracted fact.
            case Outcome.StaleReference stale -> Optional.of(asError(stale.message(), options));
            // Not an error (unsupported is a first-class answer, not an error) - never
            // suppressed by --quiet all the same, since the command the author typed did not
            // run and they must be told so. Deliberately never routed through confirmation(),
            // which --quiet would silence.
            case Outcome.CommandUnavailable unavailable -> Optional.of(commandUnavailable(unavailable, options));
            case Outcome.NoOp(var explanation) -> confirmation(options, asWarning(explanation, options));
            case Outcome.TypeRedefined redefined -> confirmation(options, typeRedefined(redefined));
            // An error, never suppressed by --quiet - the same discipline every other
            // Rejected-shaped outcome follows.
            case Outcome.TypeRedefinitionFailed failed -> Optional.of(typeRedefinitionFailed(failed, options));
            case Outcome.Inserted inserted -> confirmation(options, inserted(inserted));
            case Outcome.InsertedMany(var inserted) -> confirmation(options, inserted.stream()
                    .map(TextRenderer::inserted)
                    .collect(Collectors.joining("\n")));
            case Outcome.FactReplaced replaced -> confirmation(options, factReplaced(replaced));
            case Outcome.FactReplacedMany(var replaced, var reducedNote) -> confirmation(options,
                    withReducedNote(replaced.stream()
                            .map(TextRenderer::factReplaced)
                            .collect(Collectors.joining("\n")), reducedNote));
            case Outcome.Retracted retracted -> confirmation(options, retracted(retracted));
            case Outcome.RetractedMany(var retracted) -> confirmation(options, retracted.stream()
                    .map(TextRenderer::retracted)
                    .collect(Collectors.joining("\n")));
            case Outcome.AllRetracted(var count, var ignored, var reducedNote) -> confirmation(options,
                    withReducedNote("Retracted " + count + " fact(s).", reducedNote));
            // Neither is a confirmation of a mutation - each is the command's entire answer,
            // so neither goes through confirmation()/--quiet: there is nothing here for
            // --quiet to suppress that isn't the very thing /facts was asked for.
            case Outcome.FactsListed listed -> Optional.of(factsListed(listed));
            case Outcome.FactInspected inspected -> Optional.of(factInspected(inspected));
            // Neither is a confirmation of a mutation already visible some other way - each
            // is /fire's entire answer, the same reasoning as FactsListed/FactInspected above
            // - not suppressed by --quiet.
            case Outcome.RulesFired fired -> Optional.of(rulesFired(fired, options));
            case Outcome.FireFailed failed -> Optional.of(fireFailed(failed, options));
            case Outcome.AgendaGroupFired fired -> Optional.of(agendaGroupFired(fired, options));
            case Outcome.AgendaGroupFireFailed failed -> Optional.of(agendaGroupFireFailed(failed, options));
            case Outcome.FireInterrupted(var inner) -> Optional.of(fireInterrupted(inner, options));
            case Outcome.AgendaListed listed -> Optional.of(agendaListed(listed));
            // /query's entire answer - same reasoning, not suppressed by --quiet.
            case Outcome.QueryResult result -> Optional.of(queryResult(result, options));
            // /help's entire answer - same reasoning as FactsListed above, not suppressed by
            // --quiet.
            case Outcome.CommandsListed listed -> Optional.of(commandsListed(listed));
            case Outcome.CommandDetailed detailed -> Optional.of(commandDetailed(detailed));
            // An error, never suppressed by --quiet - the same treatment
            // Rejected/TypeRedefinitionFailed/FireFailed already get.
            case Outcome.UnknownCommand unknown -> Optional.of(asError(unknownCommand(unknown), options));
            // /list's entire answer - same reasoning as FactsListed/CommandsListed, not
            // suppressed by --quiet.
            case Outcome.SnippetsListed listed -> Optional.of(snippetsListed(listed));
            case Outcome.SnippetShown shown -> Optional.of(snippetShown(shown));
            // /rules and /types' entire answer - same reasoning, not suppressed by --quiet.
            case Outcome.RulesOverview overview -> Optional.of(rulesOverview(overview));
            case Outcome.RuleDetailShown detail -> Optional.of(ruleDetailShown(detail));
            case Outcome.TypesListed listed -> Optional.of(typesListed(listed));
            // A question, not a confirmation of a mutation that already happened - must be
            // seen to be answered, so never suppressed by --quiet.
            case Outcome.ConfirmationRequired confirmation -> Optional.of(confirmationRequired(confirmation));
            case Outcome.Dropped dropped -> confirmation(options, dropped(dropped));
            // An error, never suppressed by --quiet - the same treatment DropRefused's
            // siblings already get.
            case Outcome.DropRefused refused -> Optional.of(asError(dropRefused(refused), options));
            case Outcome.Saved saved -> confirmation(options, saved(saved));
            // An error, never suppressed by --quiet - DropRefused's own treatment.
            case Outcome.SaveFailed failed -> Optional.of(asError(saveFailed(failed), options));
            // A question, not a confirmation of a mutation that already happened -
            // ConfirmationRequired's own treatment.
            case Outcome.OverwriteConfirmationRequired overwrite ->
                    Optional.of(overwriteConfirmationRequired(overwrite));
            // An error, never suppressed - DropRefused's own treatment: the action genuinely
            // did not happen, and --quiet must not hide that.
            case Outcome.NonInteractiveConfirmationRefused refused ->
                    Optional.of(asError(nonInteractiveConfirmationRefused(refused), options));
            // /open's own summary: suppressible by --quiet only when nothing failed - a mixed
            // outcome carries at least one error, and --quiet must not suppress errors,
            // exactly as with a pure Rejected.
            case Outcome.FileLoaded loaded -> loaded.failed() == 0
                    ? confirmation(options, fileLoaded(loaded, options))
                    : Optional.of(fileLoaded(loaded, options));
            // An error, never suppressed - SaveFailed's own treatment.
            case Outcome.FileLoadRefused refused -> Optional.of(asError(fileLoadRefused(refused), options));
            // Each inner Outcome renders exactly as it would on its own - including its own
            // --quiet suppression - joined by a blank line; nothing here re-derives
            // confirmation/error/warning for the wrapper itself; there is no text that belongs
            // to EditSubmitted and not to one of the units it carries.
            case Outcome.EditSubmitted(var results) -> {
                List<String> rendered = results.stream()
                        .map(inner -> render(inner, options))
                        .flatMap(Optional::stream)
                        .toList();
                yield rendered.isEmpty() ? Optional.empty() : Optional.of(String.join("\n\n", rendered));
            }
            // A warning, suppressible exactly as an unchanged edit is: nothing was submitted and
            // nothing changed, so this belongs on NoOp's path rather than on the never-suppressed
            // one a dropped classpath entry uses - that drop is irreversible, and an
            // abandoned edit costs nothing the author's own editor buffer does not still hold.
            // The status is what tells this apart from "no changes made" at the prompt.
            case Outcome.EditAbandoned(var exitStatus) -> confirmation(options,
                    asWarning("edit abandoned - the editor exited with status " + exitStatus, options));
            // An error, never suppressed: a pending or recorded snippet's text is preserved,
            // but the author still needs to know why nothing happened.
            case Outcome.EditorUnavailable(var reason) -> Optional.of(asError("could not edit: " + reason, options));
            case Outcome.Imported imported -> confirmation(options, imported(imported));
            case Outcome.Reimported reimported -> confirmation(options, reimported(reimported));
            // An error, never suppressed by --quiet.
            case Outcome.ImportRebindingRefused refused -> Optional.of(asError(importRebindingRefused(refused), options));
            case Outcome.ClasspathExtended extended -> confirmation(options, classpathExtended(extended));
            // One confirmation for the whole batch, suppressible exactly as a single entry's is.
            case Outcome.ClasspathBatchExtended extended -> confirmation(options, classpathBatchExtended(extended));
            // An error, never suppressed - ClasspathRejected's own treatment, for the same reason.
            case Outcome.ClasspathBatchRejected rejected ->
                    Optional.of(asError(classpathBatchRejected(rejected), options));
            // The command's entire answer, not a confirmation of a mutation visible some
            // other way - FactsListed's and SnippetsListed's own treatment.
            case Outcome.ClasspathListed listed -> Optional.of(classpathListed(listed));
            // An error, never suppressed: an append to the classpath is irreversible, so a
            // refusal the author does not see is a refusal they will act on blind.
            case Outcome.ClasspathRejected rejected -> Optional.of(asError(classpathRejected(rejected), options));
            // A confirmation of a mutation - suppressible by --quiet like Dropped/Saved - except
            // when the rebuild cost something. A retracted fact and a lost global value are
            // warnings the author acts on, and the dropped-entry split applies: suppressible only when
            // there was nothing to warn about.
            case Outcome.ClasspathRemoved removed -> removed.retracted().isEmpty()
                            && removed.globalsWhoseValueWasLost().isEmpty()
                    ? confirmation(options, classpathRemoved(removed, options))
                    : Optional.of(classpathRemoved(removed, options));
            // An error, never suppressed - ClasspathRejected's own treatment, for the same
            // reason: the author asked for something that did not happen.
            case Outcome.ClasspathRemovalRefused refused ->
                    Optional.of(asError(classpathRemovalRefused(refused), options));
            // A confirmation of a mutation, suppressible by --quiet like Dropped/Saved - but only
            // when nothing was dropped. A dropped classpath entry is a warning, never suppressed
            // by --quiet, the same "suppressible only when nothing failed" split FileLoaded uses.
            case Outcome.SessionReset reset -> reset.dropped().isEmpty()
                    ? confirmation(options, "Session reset.")
                    : Optional.of(sessionReset(reset));
            // /eval's entire answer - same reasoning as QueryResult, not suppressed by
            // --quiet.
            case Outcome.Evaluated evaluated -> Optional.of(evaluated.rendered());
            // An error, never suppressed - a thrown evaluation is exactly as much an error as
            // a thrown consequence (FireFailed's own treatment).
            case Outcome.EvalFailed failed -> Optional.of(evalFailed(failed, options));
            // An error, never suppressed - UnknownCommand's own treatment for the DRL-input
            // equivalent of an unrecognized /command.
            case Outcome.NotADefinition notADefinition -> Optional.of(asError(notADefinition(notADefinition), options));
            case Outcome.GlobalDeclared declared -> confirmation(options, globalDeclared(declared));
            case Outcome.GlobalRedeclared redeclared -> confirmation(options, globalRedeclared(redeclared));
            case Outcome.GlobalAssigned assigned -> confirmation(options, globalAssigned(assigned));
            // /globals' entire answer - FactsListed's/ClasspathListed's own treatment, not
            // suppressed by --quiet.
            case Outcome.GlobalsListed listed -> Optional.of(globalsListed(listed));
            // /set's entire answer with no argument - GlobalsListed's own treatment, not
            // suppressed by --quiet.
            case Outcome.SettingsListed listed -> Optional.of(settingsListed(listed));
            case Outcome.SettingChanged changed -> confirmation(options, settingChanged(changed));
            // An error, never suppressed - UnknownCommand's own treatment for the
            // /set-argument equivalent of an unrecognized /command.
            case Outcome.UnknownSetting unknown -> Optional.of(asError(unknownSetting(unknown), options));
            // /history's entire answer - ClasspathListed's own treatment, not suppressed by
            // --quiet.
            case Outcome.HistoryListed listed -> Optional.of(historyListed(listed));
            // /session's entire answer - ClasspathListed's own treatment, not suppressed by
            // --quiet.
            case Outcome.SessionsListed listed -> Optional.of(sessionsListed(listed));
            case Outcome.SessionSwitched switched -> confirmation(options, sessionSwitched(switched));
            case Outcome.SessionCreated created -> confirmation(options, sessionCreated(created));
            case Outcome.SessionClosed closed -> confirmation(options, sessionClosed(closed));
            case Outcome.SessionRenamed renamed -> confirmation(options, sessionRenamed(renamed));
            // An error, never suppressed - UnknownSetting's own treatment.
            case Outcome.UnknownSession unknown -> Optional.of(asError(unknownSession(unknown), options));
            // An error, never suppressed - the alias grammar refused before anything was
            // created or renamed.
            case Outcome.SessionAliasRefused refused -> Optional.of(asError(refused.reason(), options));
            // An error, never suppressed - a shell always has a session.
            case Outcome.LastSessionCannotBeClosed ignored ->
                    Optional.of(asError("a shell always has a session", options));
            // An error, never suppressed - the address was refused, not silently dropped.
            case Outcome.CommandNotSessionScoped notScoped -> Optional.of(asError(
                    "/" + notScoped.commandName() + " is not addressed to a session", options));
            case Outcome.Attached attached -> confirmation(options, attached(attached));
            // An error, never suppressed - the connector declined, nothing was attached.
            case Outcome.ConnectRefused refused -> Optional.of(asError(
                    refused.connectorName() + " refused - " + refused.reason(), options));
            case Outcome.WatchCompleted completed -> Optional.of(watchCompleted(completed, options));
            case Outcome.WatchNotTriggered notTriggered -> confirmation(options,
                    "Not triggered - " + notTriggered.operation() + " did not happen within the wait.");
        };
    }

    /**
     * Each action's own rendering, in order, plus a trailing line naming a
     * budget overrun when one happened - never suppressed by {@code --quiet}, the same treatment
     * {@code /fire}'s own report already gets, since "fewer actions ran than were armed" is a
     * real behavioral fact, not a confirmation to be silenced.
     */
    private static String watchCompleted(Outcome.WatchCompleted completed, Options options) {
        String body = completed.results().stream()
                .map(result -> render(result, options).orElse(""))
                .filter(text -> !text.isEmpty())
                .collect(Collectors.joining("\n"));
        if (!completed.releasedByBudget()) {
            return body;
        }
        String note = "Released the service after the hold budget - " + completed.results().size()
                + " action(s) ran before it expired.";
        return body.isEmpty() ? note : body + "\n" + note;
    }

    private static String workingMemoryRefreshed(Outcome.WorkingMemoryRefreshed workingMemoryRefreshed, Options options) {
        Optional<String> innerText = render(workingMemoryRefreshed.inner(), options);
        String cause = switch (workingMemoryRefreshed.reason()) {
            case NEW_AGENDA_GROUP -> "the new agenda group";
            case REDEFINITION -> "the redefinition";
            case REJECTED_REDEFINITION -> "the rejected redefinition";
        };
        String note = "Working memory refreshed for " + cause + " - "
                + workingMemoryRefreshed.refiredEligibleCount() + " live fact(s) carried over and eligible to "
                + "match and fire again.";
        return innerText.map(text -> text + "\n" + note).orElse(note);
    }

    /**
     * {@code $1  Person(name="Ann", age=30)} - two spaces after the handle id, no space around
     * each field's {@code =}. Field values come from {@code FactCodec.fieldsOf} (via
     * {@code Outcome.Inserted}), never a second reflective read here.
     */
    private static String inserted(Outcome.Inserted inserted) {
        return "$" + inserted.handleId() + "  " + factLiteral(inserted.typeName(), inserted.fields());
    }

    /**
     * {@code $1  Person(name="Ann", age=31)} - identical shape to {@link #inserted}, no verb
     * prefix: an update echoes exactly as {@code /insert} echoes a new fact. Fields come from
     * {@code FactCodec.fieldsOf}, read by {@code UpdateCommand} from the new value.
     */
    private static String factReplaced(Outcome.FactReplaced replaced) {
        return withReducedNote("$" + replaced.handleId() + "  "
                + factLiteral(replaced.typeName(), replaced.fields()), replaced.reducedNote());
    }

    /**
     * The one place the "matched here, not by the engine" caveat is appended, in the
     * identical {@code " (…)"} shape {@link #factsListed} already renders it in - added by a
     * code review when {@code /delete}/{@code /update} gained the same reduced
     * pattern path {@code /facts} already had. Empty for every local mutation, so a local
     * rendering is byte-identical to what {@code 1.1.0} produced.
     */
    private static String withReducedNote(String text, @Nullable String reducedNote) {
        return text + (reducedNote != null ? " (" + reducedNote + ")" : "");
    }

    /**
     * {@code Retracted $2  Person(name="Bob", age=12)} - the same {@code "$N  "} +
     * {@link #factLiteral} shape {@link #inserted} already uses, prefixed with the verb so a
     * retraction is not misread as an insert. Fields come from {@code FactCodec.fieldsOf},
     * read by {@code DeleteCommand} before the handle was retracted.
     */
    private static String retracted(Outcome.Retracted retracted) {
        return withReducedNote("Retracted $" + retracted.handleId() + "  "
                + factLiteral(retracted.typeName(), retracted.fields()), retracted.reducedNote());
    }

    /**
     * The one output notation for a fact, built once and shared: {@code Type(field=value,
     * ...)}. {@link #inserted}, {@link #factsListed} and {@link #factInspected} all call it -
     * the literal always reads the same way regardless of which command produced the fields.
     */
    private static String factLiteral(String typeName, List<Outcome.FieldValue> fields) {
        return typeName + fieldValueList(fields);
    }

    private static String fieldValueList(List<Outcome.FieldValue> fields) {
        return fields.stream()
                .map(f -> f.name() + "=" + f.value())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * {@code /facts}, with no argument or filtered to a type: an aligned table - {@code id}/
     * {@code type}/{@code fact} columns, each padded to the widest value it holds (header
     * included) plus a fixed gap, left-aligned - followed by {@code "N fact(s)"}. An empty
     * listing renders the literal text {@code "no facts"}, not an empty table. The count
     * printed is always the real row count. A listing a {@code --limit} cut short says so, with
     * how many it left out and that the ones listed are in no particular order: a limit takes
     * whichever facts the engine enumerates first, which is not the order they were inserted.
     */
    private static String factsListed(Outcome.FactsListed listed) {
        String note = listed.reducedNote();
        String reducedSuffix = note != null ? " (" + note + ")" : "";
        if (listed.rows().isEmpty()) {
            return "no facts" + reducedSuffix;
        }

        List<String> ids = new ArrayList<>(List.of("id"));
        List<String> types = new ArrayList<>(List.of("type"));
        List<String> facts = new ArrayList<>(List.of("fact"));
        for (Outcome.FactRow row : listed.rows()) {
            ids.add("$" + row.handleId());
            types.add(row.typeName());
            facts.add(factLiteral(row.typeName(), row.fields()));
        }

        int idWidth = widest(ids) + COLUMN_GAP;
        int typeWidth = widest(types) + COLUMN_GAP;

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            text.append(' ').append(padRight(ids.get(i), idWidth))
                    .append(padRight(types.get(i), typeWidth))
                    .append(facts.get(i))
                    .append('\n');
        }
        if (listed.notListed() > 0) {
            text.append(listed.rows().size()).append(" of ").append(listed.rows().size() + listed.notListed())
                    .append(" fact(s) listed, in no particular order; ").append(listed.notListed())
                    .append(" not listed").append(reducedSuffix);
        } else {
            text.append(listed.rows().size()).append(" fact(s)").append(reducedSuffix);
        }
        return text.toString();
    }

    private static int widest(List<String> values) {
        return values.stream().mapToInt(String::length).max().orElse(0);
    }

    private static String padRight(String value, int width) {
        return value + " ".repeat(Math.max(0, width - value.length()));
    }

    /**
     * {@code /facts $N}: every field in full, one per line with its declared type, followed by
     * the same assignment-notation literal every other rendering uses, so the output can be
     * fed straight back into another command - true by construction because it is literally
     * the same {@link #factLiteral} call {@link #inserted} and {@link #factsListed} make.
     */
    private static String factInspected(Outcome.FactInspected inspected) {
        StringBuilder text = new StringBuilder("$").append(inspected.handleId()).append("  ")
                .append(inspected.typeName()).append('\n');
        for (Outcome.FactField field : inspected.fields()) {
            text.append("  ").append(field.name()).append(": ").append(field.declaredType())
                    .append(" = ").append(field.value()).append('\n');
        }
        text.append('\n').append(factLiteral(inspected.typeName(), asFieldValues(inspected.fields())));
        return text.toString();
    }

    private static List<Outcome.FieldValue> asFieldValues(List<Outcome.FactField> fields) {
        return fields.stream().map(f -> new Outcome.FieldValue(f.name(), f.value())).toList();
    }

    /**
     * {@code /help}: every command grouped under its own {@code topic}, one section per topic,
     * each topic's own commands aligned as a two-column table (syntax, help) via the same
     * {@code widest}/{@code padRight} pair {@link #factsListed} already uses. Topics appear in
     * the order their first command was encountered - {@code CommandRegistry}'s own
     * registration order, not a second, separately-maintained ordering table - so grouping
     * here must accumulate into a {@link LinkedHashMap}, never {@code Collectors.groupingBy},
     * whose own map has no ordering guarantee.
     */
    private static String commandsListed(Outcome.CommandsListed listed) {
        Map<String, List<Outcome.CommandSummary>> byTopic = new LinkedHashMap<>();
        for (Outcome.CommandSummary command : listed.commands()) {
            byTopic.computeIfAbsent(command.topic(), t -> new ArrayList<>()).add(command);
        }

        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, List<Outcome.CommandSummary>> topic : byTopic.entrySet()) {
            List<Outcome.CommandSummary> commands = topic.getValue();
            List<String> syntaxes = commands.stream().map(Outcome.CommandSummary::syntax).toList();
            int syntaxWidth = widest(syntaxes) + COLUMN_GAP;

            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(topic.getKey()).append('\n');
            for (Outcome.CommandSummary command : commands) {
                text.append("  ").append(padRight(command.syntax(), syntaxWidth))
                        .append(command.help()).append(availabilitySuffix(command.availability(),
                                command.unavailableReason())).append('\n');
            }
        }
        return text.substring(0, text.length() - 1);
    }

    /**
     * {@code /help <command>}: the full syntax, the help text, and at least one example, one
     * item per line.
     */
    private static String commandDetailed(Outcome.CommandDetailed detailed) {
        return detailed.syntax() + '\n'
                + "  " + detailed.help() + availabilitySuffix(detailed.availability(), detailed.unavailableReason())
                + '\n'
                + "  Example: " + detailed.example();
    }

    /**
     * Empty for {@link Outcome.CommandAvailabilityMark#AVAILABLE} - the identical text {@code
     * 1.1.0} rendered, on a session with nothing to mark (a byte-identical
     * requirement). {@code REDUCED} is declared in the enum ahead of any command that can
     * produce it, and rendered here the moment one does.
     */
    private static String availabilitySuffix(Outcome.CommandAvailabilityMark availability,
            @Nullable String unavailableReason) {
        String reason = unavailableReason != null ? unavailableReason : "";
        return switch (availability) {
            case AVAILABLE -> "";
            case REDUCED -> " (reduced - " + reason + ")";
            case UNAVAILABLE -> " (unavailable - " + reason + ")";
        };
    }

    /**
     * Any {@code /word} with no {@code CommandRegistry} entry. Suggestions, when any exist,
     * are re-prefixed {@code /} here rather than by {@code CommandRegistry.suggest}, which
     * knows only bare names.
     */
    private static String unknownCommand(Outcome.UnknownCommand unknown) {
        String message = "'/" + unknown.attempted() + "' is not a recognized command.";
        if (unknown.suggestions().isEmpty()) {
            return message;
        }
        String suggestions = unknown.suggestions().stream()
                .map(name -> "/" + name)
                .collect(Collectors.joining(", "));
        return message + " Did you mean: " + suggestions + "?";
    }

    /**
     * {@code /eval}: a runtime failure, named by the expression and the message the failure
     * actually carried - the same visual register as a {@code Rejected} diagnostic (colorised
     * the same way under {@code colorize}), but not {@link #rejected} itself: this is not a
     * compile diagnostic, and reusing that wording would claim a location this failure does
     * not have.
     */
    private static String evalFailed(Outcome.EvalFailed failed, Options options) {
        String header = "Error evaluating '" + failed.expression() + "': " + failed.message();
        return colorize(header, options);
    }

    /**
     * Bare input that is neither a {@code /command} nor a recognized DRL construct - names
     * {@code /eval} as the escape hatch.
     */
    private static String notADefinition(Outcome.NotADefinition notADefinition) {
        String input = notADefinition.input();
        return "'" + input + "' is not a DRL definition. Did you mean '/eval " + input + "'?";
    }

    /**
     * {@code /list}/{@code /list --all}/{@code /list <kind>}: an aligned table - {@code id}/
     * {@code kind}/{@code status}/{@code headline} columns, each padded to the widest value it
     * holds (header included) plus {@link #COLUMN_GAP}, reusing {@code widest}/{@code
     * padRight} exactly as {@link #factsListed} already does. An empty listing renders the
     * literal text {@code "nothing is defined"}, not an empty table - the same treatment
     * {@link #factsListed} gives an empty {@code FactsListed}. {@code status} is shown even
     * when every row is {@code ACTIVE} (plain {@code /list}), so this is the one render path
     * for both that case and {@code --all}.
     */
    private static String snippetsListed(Outcome.SnippetsListed listed) {
        if (listed.snippets().isEmpty()) {
            return "nothing is defined";
        }

        List<String> ids = new ArrayList<>(List.of("id"));
        List<String> kinds = new ArrayList<>(List.of("kind"));
        List<String> statuses = new ArrayList<>(List.of("status"));
        List<String> headlines = new ArrayList<>(List.of("headline"));
        for (Outcome.SnippetSummary snippet : listed.snippets()) {
            ids.add(String.valueOf(snippet.id()));
            kinds.add(snippet.kind().label());
            statuses.add(snippet.status().name().toLowerCase());
            headlines.add(snippet.headline());
        }

        int idWidth = widest(ids) + COLUMN_GAP;
        int kindWidth = widest(kinds) + COLUMN_GAP;
        int statusWidth = widest(statuses) + COLUMN_GAP;

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            text.append(' ').append(padRight(ids.get(i), idWidth))
                    .append(padRight(kinds.get(i), kindWidth))
                    .append(padRight(statuses.get(i), statusWidth))
                    .append(headlines.get(i))
                    .append('\n');
        }
        text.append(listed.snippets().size()).append(" snippet(s)");
        return text.toString();
    }

    /**
     * {@code /list <id>}: a one-line header naming the id, kind and status, then the complete
     * {@code source} untouched - no re-indentation, no re-wrapping, nothing between the reader
     * and a block they can select and paste.
     */
    private static String snippetShown(Outcome.SnippetShown shown) {
        return "[" + shown.id() + "] " + shown.kind().label() + ", " + shown.status().name().toLowerCase()
                + "\n\n" + shown.source();
    }

    /**
     * {@code /rules}: an aligned {@code id}/{@code name}/{@code salience}/{@code agenda-group}
     * table - blank agenda-group cell for {@link Optional#empty()}, never the engine's own
     * default literal - or the literal text {@code "no rules"} if empty, the same treatment
     * {@link #factsListed}/{@link #snippetsListed} give an empty listing. Followed by a
     * properly-pluralised summary line, real English plurals rather than the {@code "(s)"}
     * suffix convention {@link #factsListed}/{@link #snippetsListed} use, because {@code
     * query}/{@code queries} cannot be made to fit that convention honestly.
     */
    private static String rulesOverview(Outcome.RulesOverview overview) {
        StringBuilder text = new StringBuilder();
        if (overview.rules().isEmpty()) {
            text.append("no rules");
        } else {
            List<String> ids = new ArrayList<>(List.of("id"));
            List<String> names = new ArrayList<>(List.of("name"));
            List<String> saliences = new ArrayList<>(List.of("salience"));
            List<String> agendaGroups = new ArrayList<>(List.of("agenda-group"));
            for (Outcome.RuleSummary rule : overview.rules()) {
                ids.add(rule.snippetId() != null ? String.valueOf(rule.snippetId()) : "?");
                names.add("\"" + rule.name() + "\"");
                saliences.add(String.valueOf(rule.salience()));
                agendaGroups.add(rule.agendaGroup() != null ? rule.agendaGroup() : "");
            }

            int idWidth = widest(ids) + COLUMN_GAP;
            int nameWidth = widest(names) + COLUMN_GAP;
            int salienceWidth = widest(saliences) + COLUMN_GAP;
            for (int i = 0; i < ids.size(); i++) {
                text.append(' ').append(padRight(ids.get(i), idWidth))
                        .append(padRight(names.get(i), nameWidth))
                        .append(padRight(saliences.get(i), salienceWidth))
                        .append(agendaGroups.get(i))
                        .append('\n');
            }
        }
        text.append('\n').append(countPhrase(overview.typeCount(), "declared type", "declared types"))
                .append(", ").append(countPhrase(overview.queryCount(), "query", "queries"))
                .append(", ").append(countPhrase(overview.functionCount(), "function", "functions"))
                .append(", ").append(countPhrase(overview.globalCount(), "global", "globals"))
                .append(", ").append(countPhrase(overview.importCount(), "import", "imports"));
        return text.toString();
    }

    private static String countPhrase(int count, String singular, String plural) {
        return count + " " + (count == 1 ? singular : plural);
    }

    /**
     * {@code /rules <name>}: one attribute per line, then the verbatim source untouched - the
     * same "header then unaltered block" shape {@link #snippetShown} already established.
     */
    private static String ruleDetailShown(Outcome.RuleDetailShown detail) {
        StringBuilder text = new StringBuilder();
        text.append('"').append(detail.name()).append('"');
        if (detail.snippetId() != null) {
            text.append("  [snippet ").append(detail.snippetId()).append(']');
        }
        text.append('\n');
        text.append("  salience: ").append(detail.salience()).append('\n');
        text.append("  agenda-group: ")
                .append(detail.agendaGroup() != null ? detail.agendaGroup() : "(default)").append('\n');
        text.append("  no-loop: ").append(detail.noLoop()).append('\n');
        text.append("  lock-on-active: ").append(detail.lockOnActive()).append('\n');
        text.append("  dialect: ").append(detail.dialect()).append('\n');
        text.append('\n').append(detail.source());
        return text.toString();
    }

    /**
     * {@code /types}: one stanza per declared type - name and origin, then each field on its
     * own line, mirroring {@link #factInspected}'s own per-field-per-line shape - or the
     * literal text {@code "no types"} if empty.
     */
    private static String typesListed(Outcome.TypesListed listed) {
        if (listed.types().isEmpty()) {
            return "no types";
        }
        StringBuilder text = new StringBuilder();
        for (Outcome.TypeSummary type : listed.types()) {
            text.append(type.name()).append(" (").append(type.origin().name().toLowerCase()).append(")\n");
            for (Outcome.FieldSpec field : type.fields()) {
                text.append("  ").append(field.name()).append(" : ").append(field.type()).append('\n');
            }
        }
        return text.substring(0, text.length() - 1);
    }

    /**
     * {@code /drop}, {@code /delete} or {@code /update}: the action being confirmed - naming
     * which session it addresses once the router's own attribution has filled that in, the
     * identical no-op-until-more-than-one-session-is-live gate {@link #commandUnavailable}
     * already uses - then each fact the mutation affects in the same notation {@link
     * #factLiteral} always uses, then a fixed trailer. Never suppressed by {@code --quiet}: a
     * question, not a confirmation of a mutation that already happened.
     */
    private static String confirmationRequired(Outcome.ConfirmationRequired confirmation) {
        StringBuilder text = new StringBuilder(confirmation.action());
        // "attached" is the half of the confirmation question that says
        // why it is being asked - a local question in a two-session shell and a remote one were
        // otherwise word-for-word identical. Rendered only when there is a session name to hang
        // it on, and never for a local session, so 1.1.0's own wording is untouched.
        String sessionName = confirmation.sessionAlias() != null
                ? confirmation.sessionAlias()
                : (confirmation.session() != null ? confirmation.session().toString() : null);
        if (sessionName != null) {
            text.append(" (session ").append(sessionName)
                    .append(confirmation.attached() ? ", attached)" : ")");
        }
        text.append('\n');
        for (Outcome.FactRow row : confirmation.affectedFacts()) {
            text.append("  $").append(row.handleId()).append("  ")
                    .append(factLiteral(row.typeName(), row.fields())).append('\n');
        }
        text.append("Type 'yes' to proceed, 'no' or /cancel to abandon it.");
        return text.toString();
    }

    /**
     * {@code /drop}: one line for a rule, query, or a type with no live facts; a type with
     * retracted facts adds each one, in the same notation {@link #confirmationRequired}
     * already used to warn about them.
     */
    private static String dropped(Outcome.Dropped dropped) {
        StringBuilder text = new StringBuilder("Dropped ").append(dropped.kind().label())
                .append(" \"").append(dropped.name()).append("\"  [snippet ").append(dropped.snippetId()).append(']');
        if (!dropped.retracted().isEmpty()) {
            text.append(" and retracted ").append(dropped.retracted().size()).append(" fact(s):");
            for (Outcome.FactRow row : dropped.retracted()) {
                text.append('\n').append("  $").append(row.handleId()).append("  ")
                        .append(factLiteral(row.typeName(), row.fields()));
            }
        }
        return text.toString();
    }

    /** {@code /drop}: an error, never suppressed by {@code --quiet}. */
    private static String dropRefused(Outcome.DropRefused refused) {
        return "Cannot drop " + refused.target() + ": " + refused.reason();
    }

    /**
     * {@code /save}: states plainly that only definitions were saved - working memory is not
     * persisted - never left to be inferred from what this outcome does not carry.
     */
    private static String saved(Outcome.Saved saved) {
        return "Saved " + saved.count() + " definition(s) to " + saved.path()
                + " (working memory not included).";
    }

    /** {@code /save}: an error, never suppressed by {@code --quiet}. */
    private static String saveFailed(Outcome.SaveFailed failed) {
        return "Could not save to " + failed.path() + ": " + failed.reason();
    }

    /**
     * {@code Loaded N definition(s) from <path>.} when nothing failed - {@link #saved}'s own
     * style; with a per-failure {@link #diagnosticBlock}, each prefixed by the file line it
     * began on, when {@code failed > 0}. The file line and the diagnostic's own located line
     * are two different coordinate systems and are printed separately, never merged into one
     * invented number - the same discipline {@code DiagnosticMapper} already follows for the
     * preamble offset.
     */
    private static String fileLoaded(Outcome.FileLoaded loaded, Options options) {
        String summary = "Loaded " + loaded.succeeded() + " definition(s) from " + loaded.path()
                + (loaded.failed() == 0 ? "." : ", " + loaded.failed() + " failed:");
        if (loaded.failed() == 0) {
            return summary;
        }
        StringBuilder text = new StringBuilder(summary);
        for (Outcome.FileLoadFailure failure : loaded.failures()) {
            text.append("\n  file line ").append(failure.fileLine()).append(':');
            for (Outcome.Diagnostic diagnostic : failure.diagnostics()) {
                text.append('\n').append(diagnosticBlock(diagnostic, options).indent(4).stripTrailing());
            }
        }
        return text.toString();
    }

    /**
     * {@code /reset} with at least one classpath entry it could not replay - "Session
     * reset." plus one indented line per drop, naming the entry and why.
     */
    private static String sessionReset(Outcome.SessionReset reset) {
        StringBuilder text = new StringBuilder("Session reset.");
        for (Outcome.DroppedClasspathEntry dropped : reset.dropped()) {
            text.append("\n  dropped ").append(dropped.path()).append(": ").append(dropped.reason());
        }
        return text.toString();
    }

    private static String fileLoadRefused(Outcome.FileLoadRefused refused) {
        return "Could not open " + refused.path() + ": " + refused.reason();
    }

    /**
     * Names both ways out of a policy-driven confirmation a
     * script hit - {@code --force} on the command, or {@code --ask=none} for the whole run -
     * since a script author needs the answer in the message, not in the manual. A non-policy
     * confirmation ({@code /save}'s own overwrite question) names only {@code --force}, the one
     * way out it actually has.
     */
    private static String nonInteractiveConfirmationRefused(Outcome.NonInteractiveConfirmationRefused refused) {
        String waysOut = refused.policyDriven()
                ? " Use --force on the command, or --ask=none for the run, to answer without asking."
                : " Use --force on the command to answer without asking.";
        return refused.question() + " needs confirmation, but no interactive session is available. Not run." + waysOut;
    }

    /** {@code import ...}: {@code Imported com.acme.pricing.Order}. */
    private static String imported(Outcome.Imported imported) {
        return "Imported " + (imported.staticImport() ? "static " : "") + imported.fullyQualifiedName()
                + "  [snippet " + imported.snippetId() + "]";
    }

    /**
     * The same type imported again. Says plainly that nothing moved: the snippet is
     * superseded, the meaning is not, and an author who typed it twice deserves to be told
     * that rather than left to infer it from a "replaced" they cannot explain.
     */
    private static String reimported(Outcome.Reimported reimported) {
        return "Imported %s  [snippet %d, was snippet %d]. %s already meant this; nothing changed."
                .formatted(reimported.fullyQualifiedName(), reimported.snippetId(), reimported.previousSnippetId(), reimported.name());
    }

    /**
     * The refusal for a name already bound by an import: an error, never suppressed.
     *
     * <p>Names both types, because the author's question is "what is it bound to, and why not
     * mine", and names the snippet holding the binding so {@code /list} can show it. Closes
     * with the escape hatch, worded as {@code /classpath add}'s own refusal is: a fresh rule
     * base plus a cleared {@code SnippetStore} both forget the binding, so {@code /reset} is
     * the way out.
     */
    private static String importRebindingRefused(Outcome.ImportRebindingRefused refused) {
        return "Cannot import " + refused.attemptedFullyQualifiedName() + ": "
                + refused.name() + " is already bound to " + refused.boundFullyQualifiedName()
                + "  [snippet " + refused.boundSnippetId() + "].\n"
                + "A simple name can be bound only once in a session, and the binding cannot be "
                + "released. /reset to bind " + refused.name() + " to a different type.";
    }

    /**
     * {@code global <type> <name>} declared for the first time - {@code "Declared global
     * java.util.List auditLog  [snippet 5]"}, plus a trailing line naming the invalidation
     * cost when this declaration rewrote any active rule or query: the cost must be reported,
     * not merely incurred.
     */
    private static String globalDeclared(Outcome.GlobalDeclared declared) {
        String header = "Declared global " + declared.declaredType() + " " + declared.name()
                + "  [snippet " + declared.snippetId() + "]";
        return header + invalidationSuffix(declared.rulesInvalidated(), declared.queriesInvalidated());
    }

    /**
     * A {@code global} redefined under a name already active - {@code Replaced}'s own
     * {@code "[snippet N, was snippet M]"} wording, plus the same invalidation suffix
     * {@link #globalDeclared} uses.
     */
    private static String globalRedeclared(Outcome.GlobalRedeclared redeclared) {
        String header = "Redeclared global %s %s  [snippet %d, was snippet %d]"
                .formatted(redeclared.declaredType(), redeclared.name(), redeclared.snippetId(), redeclared.previousSnippetId());
        return header + invalidationSuffix(redeclared.rulesInvalidated(), redeclared.queriesInvalidated());
    }

    private static String invalidationSuffix(int rulesInvalidated, int queriesInvalidated) {
        if (rulesInvalidated == 0 && queriesInvalidated == 0) {
            return "";
        }
        return "%n%s and %s will re-match on the next /fire."
                .formatted(countPhrase(rulesInvalidated, "rule", "rules"), countPhrase(queriesInvalidated, "query", "queries"));
    }

    /** {@code /global <name> = <expr>}: {@code "auditLog = []"}, the shared value notation. */
    private static String globalAssigned(Outcome.GlobalAssigned assigned) {
        return assigned.name() + " = " + assigned.renderedValue();
    }

    /**
     * {@code /globals}' whole answer - {@code FactsListed}'s own aligned-column convention,
     * one row per declared global, unassigned ones showing {@code "null"}, the shared rule for
     * an unset value rather than a special marker.
     */
    private static String globalsListed(Outcome.GlobalsListed listed) {
        if (listed.rows().isEmpty()) {
            return "no globals";
        }

        List<String> names = new ArrayList<>(List.of("name"));
        List<String> types = new ArrayList<>(List.of("type"));
        List<String> values = new ArrayList<>(List.of("value"));
        for (Outcome.GlobalRow row : listed.rows()) {
            names.add(row.name());
            types.add(row.declaredType());
            values.add(row.renderedValue());
        }

        int nameWidth = widest(names) + COLUMN_GAP;
        int typeWidth = widest(types) + COLUMN_GAP;

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            text.append(' ').append(padRight(names.get(i), nameWidth))
                    .append(padRight(types.get(i), typeWidth))
                    .append(values.get(i))
                    .append('\n');
        }
        text.append(listed.rows().size()).append(" global(s)");
        return text.toString();
    }

    /**
     * {@code /set}'s whole answer with no argument - {@link #globalsListed}'s own
     * aligned-column convention, three columns instead of two: {@code name}, {@code value},
     * {@code default}. Unreachable empty case kept for the same defensive reason {@link
     * #globalsListed} keeps one: {@code Settings} is never emptied by anything this shell does
     * today, but a renderer that could not cope with it anyway would be a landmine.
     */
    private static String settingsListed(Outcome.SettingsListed listed) {
        if (listed.rows().isEmpty()) {
            return "no settings";
        }

        List<String> names = new ArrayList<>(List.of("name"));
        List<String> values = new ArrayList<>(List.of("value"));
        List<String> defaults = new ArrayList<>(List.of("default"));
        for (Outcome.SettingRow row : listed.rows()) {
            names.add(row.name());
            values.add(row.value());
            defaults.add(row.defaultValue());
        }

        int nameWidth = widest(names) + COLUMN_GAP;
        int valueWidth = widest(values) + COLUMN_GAP;

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            text.append(' ').append(padRight(names.get(i), nameWidth))
                    .append(padRight(values.get(i), valueWidth))
                    .append(defaults.get(i))
                    .append('\n');
        }
        return text.substring(0, text.length() - 1);
    }

    /** {@code /set <name> <value>}: {@code "table.max-width = 120"}, GlobalAssigned's own notation. */
    private static String settingChanged(Outcome.SettingChanged changed) {
        return changed.name() + " = " + changed.value();
    }

    /**
     * {@code /set <unknown> <value>} - {@link #unknownCommand}'s own wording, "setting" for
     * "command", listing every known name rather than a Levenshtein-suggested subset:
     * exhaustive, not a guess.
     */
    private static String unknownSetting(Outcome.UnknownSetting unknown) {
        String message = "'" + unknown.attempted() + "' is not a recognized setting.";
        if (unknown.knownNames().isEmpty()) {
            return message;
        }
        return message + " Known settings: " + String.join(", ", unknown.knownNames());
    }

    /**
     * {@code /classpath add}: the resolved absolute path, then what the rebuild that proved
     * the entry harmless found, including the facts it did not disturb.
     */
    private static String classpathExtended(Outcome.ClasspathExtended extended) {
        return "Added: " + extended.resolvedPath() + "\n"
                + rebuiltRuleBase(extended.ruleCount(), extended.queryCount(), extended.factCount());
    }

    /** {@code --classpath} with several entries: how many, then the rebuild line a single add prints. */
    private static String classpathBatchExtended(Outcome.ClasspathBatchExtended extended) {
        return "Added " + extended.resolvedPaths().size() + " classpath entries.\n"
                + rebuiltRuleBase(extended.ruleCount(), extended.queryCount(), extended.factCount());
    }

    private static String rebuiltRuleBase(int ruleCount, int queryCount, long factCount) {
        return "Rebuilt rule base: " + ruleCount + " rule(s), " + queryCount + " query(-ies). "
                + factCount + " fact(s) preserved.";
    }

    /**
     * {@code /classpath}: one entry per line, in resolution order. An empty classpath is
     * stated, not rendered as a blank listing - the same "say so rather than show nothing"
     * rule {@code /facts} and {@code /list} already follow.
     */
    private static String classpathListed(Outcome.ClasspathListed listed) {
        if (listed.entries().isEmpty()) {
            return "The session classpath is empty.";
        }
        return String.join("\n", listed.entries());
    }

    /**
     * {@code /history}: each entry's own sequence number and headline, one per line -
     * {@code ClasspathListed}'s own "plain statement when empty" treatment, since a numbered
     * table with zero rows reads as broken, not empty.
     */
    private static String historyListed(Outcome.HistoryListed listed) {
        if (listed.entries().isEmpty()) {
            return "Nothing has been typed yet this session.";
        }
        return listed.entries().stream()
                .map(row -> row.sequenceNumber() + "  " + row.headline())
                .collect(Collectors.joining("\n"));
    }

    /** {@code /session}: every live session, one per line, oldest first. */
    private static String sessionsListed(Outcome.SessionsListed listed) {
        return listed.sessions().stream()
                .map(row -> sessionLabel(row.id(), row.alias(), row.current()))
                .collect(Collectors.joining("\n"));
    }

    /** {@code #2} alone, {@code #2 api} with an alias, {@code #2 api (current)} for the current target. */
    private static String sessionLabel(SessionId id, @Nullable String alias, boolean current) {
        String label = id + (alias != null ? " " + alias : "");
        return current ? label + " (current)" : label;
    }

    private static String sessionSwitched(Outcome.SessionSwitched switched) {
        return "now addressing " + sessionLabel(switched.id(), switched.alias(), false);
    }

    private static String sessionCreated(Outcome.SessionCreated created) {
        return "created " + sessionLabel(created.id(), created.alias(), false);
    }

    /**
     * {@code /connect}: what it attached to and in which mode,
     * and which session - {@code sessionLabel}'s own id/alias rendering, {@code sessionCreated}'s
     * own register, since attaching mints a session exactly the way {@code /session new} does.
     */
    private static String attached(Outcome.Attached attached) {
        String mode = attached.mode() == Connector.Mode.READ_ONLY ? "read-only" : "read-write";
        return "attached " + sessionLabel(attached.id(), attached.alias(), false)
                + " to " + attached.connectorName() + " (" + attached.address() + "), " + mode;
    }

    /**
     * {@code /session close}: which session closed, then - only when it was the one being
     * addressed - which one is current now.
     */
    private static String sessionClosed(Outcome.SessionClosed closed) {
        String label = "closed " + sessionLabel(closed.id(), closed.alias(), false);
        SessionId newCurrent = closed.newCurrent();
        return newCurrent != null
                ? label + "\nnow addressing " + sessionLabel(newCurrent, closed.newCurrentAlias(), false)
                : label;
    }

    private static String sessionRenamed(Outcome.SessionRenamed renamed) {
        return renamed.id() + " is now aliased \"" + renamed.alias() + "\"";
    }

    /**
     * {@code --session}/{@code /session} naming a session that is not live - {@link
     * #unknownSetting}'s own shape, "session" for "setting": exhaustive, not a Levenshtein-suggested
     * subset.
     */
    private static String unknownSession(Outcome.UnknownSession unknown) {
        String message = "'" + unknown.attempted() + "' is not a live session.";
        if (unknown.live().isEmpty()) {
            return message;
        }
        return message + " Live: " + String.join(", ", unknown.live());
    }

    /**
     * A refused batch: each refused entry on its own line with its own reason, or - when every
     * entry was usable and the whole candidate classpath broke something - the broken snippets,
     * laid out exactly as {@link #classpathRejected} lays them out.
     */
    private static String classpathBatchRejected(Outcome.ClasspathBatchRejected rejected) {
        StringBuilder text = new StringBuilder();
        if (!rejected.refusals().isEmpty()) {
            text.append("Cannot add these classpath entries; none was added:");
            for (Outcome.EntryRefusal refusal : rejected.refusals()) {
                text.append("\n  ").append(refusal.path()).append(": ").append(refusal.reason());
            }
            return text.toString();
        }
        text.append("Cannot add these classpath entries: they stop definitions in this session from compiling");
        for (Outcome.BrokenSnippet broken : rejected.broken()) {
            text.append("\n  ").append(snippetLabel(broken));
            for (String reason : broken.reasons()) {
                reason.lines().forEach(line -> text.append("\n    ").append(line));
            }
        }
        text.append("\nThe session classpath is unchanged. /reset, then add these entries again, to take them anyway.");
        return text.toString();
    }

    /**
     * {@code /classpath add}: an error, never suppressed by {@code --quiet}.
     *
     * <p>Closes with the escape hatch when - and only when - existing snippets are what
     * refused the entry: an entry that would break the session is never appended, so the
     * author who wants it anyway has to be told the one way to get it. A path that simply does
     * not exist needs no such advice, and offering it there would be noise.
     *
     * <p><b>It names {@code /reset}.</b> The poisoning is carried by the definitions that
     * collide with the new entry, not by the entry itself: {@code /reset} discards every
     * snippet, so a {@code /classpath add} retried afterward has nothing left to collide with.
     *
     * <p>An engine message can span several lines (the field diff a redeclaration clash
     * prints, for instance). Every line of it is indented to the same depth, so a multi-line
     * reason still reads as belonging to its snippet - the text itself is reproduced exactly
     * as the engine wrote it, only its left margin is this renderer's business.
     */
    private static String classpathRejected(Outcome.ClasspathRejected rejected) {
        StringBuilder text = new StringBuilder();
        text.append("Cannot add ").append(rejected.path()).append(": ").append(rejected.reason());
        for (Outcome.BrokenSnippet broken : rejected.broken()) {
            text.append("\n  ").append(snippetLabel(broken));
            for (String reason : broken.reasons()) {
                reason.lines().forEach(line -> text.append("\n    ").append(line));
            }
        }
        if (!rejected.broken().isEmpty()) {
            text.append("\nThe session classpath is unchanged. /reset, then add this entry "
                    + "again, to take it anyway.");
        }
        return text.toString();
    }

    /**
     * {@code /classpath remove}: what went, and what it cost. The costs are stated even when
     * they are the whole of the news - a removal that retracted every fact in working memory is
     * not a quiet success - and the surviving counts are stated alongside so the author can see
     * that the definitions came through.
     */
    private static String classpathRemoved(Outcome.ClasspathRemoved removed, Options options) {
        StringBuilder text = new StringBuilder();
        text.append("Removed: ").append(removed.resolvedPath()).append("\n")
                .append("Rebuilt rule base: ").append(removed.rules()).append(" rule(s), ")
                .append(removed.queries()).append(" query(-ies), every snippet id unchanged.");
        if (!removed.retracted().isEmpty()) {
            text.append("\n").append(asWarning(
                    "working memory could not survive the rebuild - " + removed.retracted().size()
                            + " fact(s) retracted, and fact ids restart at $1:", options));
            for (Outcome.FactRow row : removed.retracted()) {
                text.append("\n  ").append(factLiteral(row.typeName(), row.fields()));
            }
            text.append("\n  ").append("Copy the values above to re-insert them.");
        }
        if (!removed.globalsWhoseValueWasLost().isEmpty()) {
            text.append("\n").append(asWarning(
                    "still declared, but the assigned value did not survive the rebuild: "
                            + String.join(", ", removed.globalsWhoseValueWasLost()), options));
        }
        return text.toString();
    }

    /**
     * {@code /classpath remove}: the refusal. Deliberately not {@link #classpathRejected}'s
     * text - that one says "Cannot add" and points at {@code /reset} as the way to take an entry
     * anyway, and neither applies to a removal that was refused because something needs the
     * entry.
     */
    private static String classpathRemovalRefused(Outcome.ClasspathRemovalRefused refused) {
        StringBuilder text = new StringBuilder();
        text.append("Cannot remove ").append(refused.path()).append(": ").append(refused.reason());
        for (Outcome.BrokenSnippet broken : refused.broken()) {
            text.append("\n  ").append(snippetLabel(broken));
            for (String reason : broken.reasons()) {
                reason.lines().forEach(line -> text.append("\n    ").append(line));
            }
        }
        if (!refused.broken().isEmpty()) {
            text.append("\nThe session classpath is unchanged. /drop those definitions first to "
                    + "remove this entry.");
        }
        return text.toString();
    }

    /** {@code snippet 3 (Person)}, or just the resource name for a path this shell never wrote. */
    private static String snippetLabel(Outcome.BrokenSnippet broken) {
        if (broken.snippetId() == null) {
            return broken.name();
        }
        return "snippet " + broken.snippetId() + " (" + broken.name() + ")";
    }

    /** {@code /save}: a question, never suppressed by {@code --quiet}. */
    private static String overwriteConfirmationRequired(Outcome.OverwriteConfirmationRequired overwrite) {
        return overwrite.path() + " already exists. Type 'yes' to overwrite it, 'no' or /cancel to abandon it.";
    }

    /**
     * Follows each construct's own wording literally, brackets and all, rather than forcing
     * every kind to agree: a declared type's {@code Defined} carries no snippet id, a rule's
     * does. An anonymous rule's name renders exactly like any other rule's - the point of
     * giving it a real name is that nothing downstream, including this method, needs to know
     * it was generated.
     */
    private static String defined(Outcome.Defined defined) {
        return switch (defined.kind()) {
            case DECLARE -> "Declared type " + defined.name() + fieldList(defined.fields());
            case RULE -> "Defined rule \"" + defined.name() + "\"  [snippet " + defined.snippetId() + "]";
            // The same fieldList helper DECLARE already uses - a parameter list is
            // structurally the same shape as a declared type's field list, so it reads
            // naturally as a signature: "Defined function twice(n: int)  [snippet 6]".
            case FUNCTION -> "Defined function " + defined.name() + fieldList(defined.fields())
                    + "  [snippet " + defined.snippetId() + "]";
            // Quoted name, raw "type name" parameter order, no colons - not fieldList's
            // "name: type" shape (FUNCTION's own convention): the same FieldSpec data, a
            // different rendering per kind.
            case QUERY -> "Defined query \"" + defined.name() + "\"" + queryParameterList(defined.fields())
                    + "  [snippet " + defined.snippetId() + "]";
            // Imports and globals are genuinely unreachable through this outcome today, since
            // each reports its own dedicated one instead. But a render path is the wrong place
            // to assert that: something incomplete beats nothing. An honest, degraded rendering
            // rather than a throw, so a future caller reaching here is told something instead of
            // crashing the renderer.
            case IMPORT, GLOBAL -> "Defined " + defined.kind().label() + " " + defined.name();
        };
    }

    /**
     * The {@code [snippet N, was snippet M]} wording. {@code DECLARE} never reaches this
     * switch: a declared type's redefinition always reports {@link Outcome.TypeRedefined}
     * instead, so {@code Outcome.Replaced} is never constructed with {@code
     * SnippetKind.DECLARE} - only {@code RULE} reaches here.
     */
    private static String replaced(Outcome.Replaced replaced) {
        String suffix = "  [snippet " + replaced.snippetId() + ", was snippet "
                + replaced.previousSnippetId() + "]";
        return switch (replaced.kind()) {
            case RULE -> "Replaced rule \"" + replaced.name() + "\"" + suffix;
            // A function's name is bare in DRL (`function int twice(...)`, not a quoted
            // string the way a rule's is), so this case does not copy RULE's wording.
            case FUNCTION -> "Replaced function " + replaced.name() + suffix;
            // A query's name is quoted in DRL, like a rule's - RULE's own wording, not
            // FUNCTION's bare one.
            case QUERY -> "Replaced query \"" + replaced.name() + "\"" + suffix;
            // A declared type never reaches this switch, and imports and globals are
            // unreachable through this outcome entirely. An honest, degraded rendering is still
            // cheaper and safer than a throw a render path has no business making.
            case DECLARE, IMPORT, GLOBAL -> "Replaced " + replaced.kind().label() + " " + replaced.name() + suffix;
        };
    }

    /**
     * {@code Replaced type Person  [snippet 7, was snippet 2]}. When facts of the type
     * existed, {@link #retractedFactsBlock} follows on its own line; when none did, this is
     * the whole rendering.
     */
    private static String typeRedefined(Outcome.TypeRedefined redefined) {
        String first = "Replaced type " + redefined.name() + "  [snippet " + redefined.snippetId()
                + ", was snippet " + redefined.previousSnippetId() + "]"
                + (redefined.kept() > 0 ? ". Kept " + redefined.kept() + " fact(s)." : "");
        return redefined.retracted().isEmpty()
                ? first
                : first + "\n" + retractedFactsBlock(redefined.retracted());
    }

    /**
     * {@code Retracted N fact(s) - a type change invalidates them:} followed by one
     * {@link #factLiteral} line per fact and a closing instruction to paste them back - a
     * re-insertable listing. No type name in the header: {@code retracted} can hold facts of
     * more than one declared type, since a genuine redefinition of one costs every declared
     * type's facts, not only the one named - so the header cannot honestly claim one type
     * either. Shared by {@link #typeRedefined} (the success path) and
     * {@link #typeRedefinitionFailed} (the accepted deviation from leaving the session
     * untouched on failure) rather than duplicated: both list exactly the same thing for
     * exactly the same reason.
     */
    private static String retractedFactsBlock(List<Outcome.FactRow> retracted) {
        StringBuilder text = new StringBuilder();
        text.append("Retracted ").append(retracted.size())
                .append(" fact(s) - a type change invalidates them:");
        for (Outcome.FactRow row : retracted) {
            text.append('\n').append("  ").append(factLiteral(row.typeName(), row.fields()));
        }
        text.append('\n').append("Copy the values above to re-insert them.");
        return text.toString();
    }

    /**
     * A type redefinition the live build rejected after its trial build accepted it, with facts
     * of every declared type already retracted for the attempt. Deliberately does not reuse
     * {@link #rejected}'s own closing line - "Rule base and working memory unchanged" would be
     * false here - stating instead that the previous definition remains in force (true;
     * {@code RuleBase.replace}'s own compensation restores it), how many facts were put back
     * under it, and what could not be, via the same {@link #retractedFactsBlock} the success
     * path uses. The re-arming is said by the refresh wrapped around it.
     */
    private static String typeRedefinitionFailed(Outcome.TypeRedefinitionFailed failed, Options options) {
        StringBuilder text = new StringBuilder();
        for (Outcome.Diagnostic diagnostic : failed.diagnostics()) {
            text.append(diagnosticBlock(diagnostic, options)).append('\n');
        }
        text.append("Snippet rejected. The previous definition of ").append(failed.name())
                .append(" remains in force.");
        if (failed.kept() > 0) {
            text.append('\n').append("Put back ").append(failed.kept())
                    .append(" fact(s) under the restored definitions.");
        }
        if (!failed.retracted().isEmpty()) {
            text.append('\n').append(retractedFactsBlock(failed.retracted())).append('\n');
            text.append("These facts could not be restored under the definitions now in force.");
        }
        return text.toString();
    }

    /**
     * {@code /fire}: {@code "N rule(s) fired:"} followed by one {@code  "name"  count} line
     * per rule, in firing order (never re-sorted). Any console output a consequence itself
     * produced reaches the real terminal directly, captured separately from the rule-firing
     * text - it is not this renderer's concern and not reproduced here. {@code total == 0}
     * renders the literal wording {@code "0 rule(s) fired"}, word for word.
     *
     * <p>{@code limitReached}'s own line reads {@code "The limit was reached."} alone, not
     * "... and activations remain" - there is no way to tell "the bound stopped this call"
     * apart from "the bound happened to equal exactly how many activations were eligible, so
     * none remain" without a second, speculative fire; wording a remainder as fact would
     * assert something unverified for that second case.
     */
    private static String rulesFired(Outcome.RulesFired fired, Options options) {
        String frame = consequenceOutputFrame(fired.consequenceOutput(), options);
        if (fired.total() == 0) {
            return frame + "0 rule(s) fired";
        }
        StringBuilder text = new StringBuilder(frame).append(fired.total()).append(" rule(s) fired:\n");
        text.append(ruleFiringLines(fired.byRule()));
        if (fired.limitReached()) {
            text.append("The limit was reached.");
        } else {
            text.setLength(text.length() - 1);
        }
        return text.toString();
    }

    /**
     * The consequence-output channel: each captured line marked {@code > }, cyan under
     * {@code colorEnabled}, shown before the fired-count summary (the consequence's own output
     * line, then "N rule(s) fired"). Blank {@code consequenceOutput} (nothing was written)
     * produces no frame at all, not an empty one - the empty string, not even a trailing
     * newline.
     */
    private static String consequenceOutputFrame(String consequenceOutput, Options options) {
        if (consequenceOutput.isBlank()) {
            return "";
        }
        StringBuilder frame = new StringBuilder();
        for (String line : consequenceOutput.split("\n", -1)) {
            frame.append(colorize(CYAN, "> " + line, options)).append('\n');
        }
        return frame.toString();
    }

    /**
     * The rule-name column's own alignment: each quoted rule name padded to the widest one
     * (plus a fixed gap) - the same "widest value plus a fixed gap" rule established for
     * {@code /facts}, applied here to this column instead of inventing a second alignment
     * convention. The gap here is narrower than {@link #COLUMN_GAP} ({@code /facts}'s own
     * gap) - the two tables are not required to share one constant, only the same rule for
     * computing a gap.
     */
    private static final int RULE_NAME_GAP = 2;

    private static String ruleFiringLines(List<Outcome.RuleFiring> byRule) {
        List<String> quotedNames =
                byRule.stream().map(f -> "\"" + f.ruleName() + "\"").toList();
        int width = widest(quotedNames) + RULE_NAME_GAP;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < byRule.size(); i++) {
            text.append("  ").append(padRight(quotedNames.get(i), width))
                    .append(byRule.get(i).count()).append('\n');
        }
        return text.toString();
    }

    /**
     * A thrown consequence, named by rule and message - the same visual register as a
     * {@code Rejected} diagnostic (colorised the same way under {@code colorize}) but not
     * {@link #rejected} itself: a thrown consequence is not a rejected snippet, and reusing
     * that wording would claim the session was left untouched when here it was not.
     *
     * <p>The trailing line is unconditional, not gated on any particular cause: general to
     * <em>any</em> thrown consequence - the activation for the fact that threw is discarded
     * whether or not a null global was the culprit - so it is stated plainly rather than
     * inferred from the exception's own text. Without it, an author who fixes the exact thing
     * this error told them to fix and fires again sees a bare, unexplained {@code 0}.
     */
    private static String fireFailed(Outcome.FireFailed failed, Options options) {
        StringBuilder text = new StringBuilder(consequenceOutputFrame(failed.consequenceOutput(), options));
        if (failed.firedBeforeFailure() > 0) {
            text.append(failed.firedBeforeFailure()).append(" rule(s) fired:\n");
            text.append(ruleFiringLines(failed.byRule()));
        }
        String header = "Error: rule \"" + failed.ruleName() + "\" threw: " + failed.message();
        text.append(colorize(header, options));
        text.append("\nThe activation for this fact is now lost - re-insert or /update it to re-match.");
        text.append(stackTraceSuffix(failed.cause(), options));
        return text.toString();
    }

    /**
     * A stack trace on request - {@code /set fire.stack-trace true} is that request. Empty (no
     * suffix at all, not an empty line) unless both the setting is on <em>and</em> a cause
     * actually exists: a constraint's own {@code ConstraintEvaluationException} carries no
     * cause chain worth printing beyond the message already shown.
     */
    private static String stackTraceSuffix(@Nullable Throwable cause, Options options) {
        if (!options.stackTraceOnRequest() || cause == null) {
            return "";
        }
        java.io.StringWriter sw = new java.io.StringWriter();
        cause.printStackTrace(new java.io.PrintWriter(sw));
        return "\n" + sw;
    }

    /**
     * {@code /fire --agenda-group <g>}: {@link #rulesFired}'s own shape, with the focused
     * group named up front.
     */
    private static String agendaGroupFired(Outcome.AgendaGroupFired fired, Options options) {
        String frame = consequenceOutputFrame(fired.consequenceOutput(), options);
        String header = "Focused agenda group \"" + fired.group() + "\": ";
        if (fired.total() == 0) {
            return frame + header + "0 rule(s) fired";
        }
        StringBuilder text = new StringBuilder(frame).append(header)
                .append(fired.total()).append(" rule(s) fired:\n");
        text.append(ruleFiringLines(fired.byRule()));
        if (fired.limitReached()) {
            text.append("The limit was reached.");
        } else {
            text.setLength(text.length() - 1);
        }
        return text.toString();
    }

    /** {@code /fire --agenda-group <g>}: {@link #fireFailed}'s own shape, with the focused group named. */
    private static String agendaGroupFireFailed(Outcome.AgendaGroupFireFailed failed, Options options) {
        StringBuilder text = new StringBuilder(consequenceOutputFrame(failed.consequenceOutput(), options));
        if (failed.firedBeforeFailure() > 0) {
            text.append("Focused agenda group \"").append(failed.group()).append("\": ")
                    .append(failed.firedBeforeFailure()).append(" rule(s) fired:\n");
            text.append(ruleFiringLines(failed.byRule()));
        }
        String header = "Error: rule \"" + failed.ruleName() + "\" threw: " + failed.message();
        text.append(colorize(header, options));
        text.append("\nThe activation for this fact is now lost - re-insert or /update it to re-match.");
        text.append(stackTraceSuffix(failed.cause(), options));
        return text.toString();
    }

    /**
     * {@code /fire}/{@code /fire --agenda-group <g>} interrupted: a warning, not an error -
     * the author asked for this - stated first, then {@code inner}'s own rendering in full,
     * reporting the interruption and how many activations had fired, in that order, never
     * gated on {@code --quiet}: {@link Outcome.RulesFired}/{@link Outcome.AgendaGroupFired}
     * are never suppressed by it either.
     */
    private static String fireInterrupted(Outcome inner, Options options) {
        String header = asWarning("Interrupted - the engine was halted.", options);
        String innerText = render(inner, options).orElse("");
        return innerText.isBlank() ? header : header + "\n" + innerText;
    }

    /**
     * {@code /agenda}: every group's own block, headed by its name, one line per pending
     * activation - the rule name, then each matched fact rendered the same way {@code
     * /facts}/{@code /query} already render one. An empty agenda is stated, not left as a bare
     * blank line.
     */
    private static String agendaListed(Outcome.AgendaListed listed) {
        if (listed.groups().isEmpty()) {
            return "No pending activations.";
        }
        StringBuilder text = new StringBuilder();
        for (Outcome.PendingActivationGroup group : listed.groups()) {
            text.append(group.group()).append(":\n");
            for (Outcome.PendingActivation activation : group.activations()) {
                text.append("  \"").append(activation.ruleName()).append("\"  ")
                        .append(String.join(", ", activation.matchedFacts())).append('\n');
            }
        }
        text.setLength(text.length() - 1);
        return text.toString();
    }

    /**
     * {@code /query <patterns>}: dispatches on {@link Outcome.QueryResult#layout()} - {@code
     * TABLE} is {@code $n}/{@code $a}/{@code $t} headers, one row per match, then {@code "N
     * row(s)"}, the same "widest value plus a fixed gap" rule (and the same
     * {@link #COLUMN_GAP}) {@link #factsListed} already established; {@code WRAP} is the
     * identical table with truncation skipped; {@code VERTICAL} is {@link #queryResultVertical}.
     */
    private static String queryResult(Outcome.QueryResult result, Options options) {
        if (result.layout() == Outcome.Layout.VERTICAL) {
            return queryResultVertical(result);
        }
        boolean truncate = result.layout() == Outcome.Layout.TABLE;

        List<String> columns = result.columns();
        int columnCount = columns.size();
        List<List<String>> columnCells = new ArrayList<>();
        for (String column : columns) {
            columnCells.add(new ArrayList<>(List.of(column)));
        }
        for (Outcome.QueryRow row : result.rows()) {
            List<Outcome.FieldValue> cells = row.cells();
            for (int i = 0; i < columnCount; i++) {
                String value = cells.get(i).value();
                columnCells.get(i).add(truncate ? truncate(value, options.tableWidth()) : value);
            }
        }

        int[] widths = new int[columnCount];
        for (int i = 0; i < columnCount; i++) {
            widths[i] = widest(columnCells.get(i)) + COLUMN_GAP;
        }

        StringBuilder text = new StringBuilder();
        int lineCount = 1 + result.rows().size();
        for (int lineIndex = 0; lineIndex < lineCount; lineIndex++) {
            text.append(' ');
            for (int col = 0; col < columnCount; col++) {
                String value = columnCells.get(col).get(lineIndex);
                text.append(col == columnCount - 1 ? value : padRight(value, widths[col]));
            }
            text.append('\n');
        }
        text.append(result.rows().size()).append(" row(s)");
        return text.toString();
    }

    /**
     * A single value cell wider than {@code tableWidth} is shortened to {@code tableWidth - 3}
     * characters plus {@link #ELLIPSIS} - never a header cell, and column widths are never
     * redistributed to squeeze a table narrower than its columns' combined width; only an
     * individual overlong value is shortened.
     */
    private static String truncate(String value, int tableWidth) {
        int budget = tableWidth - ELLIPSIS.length();
        if (value.length() <= tableWidth || budget <= 0) {
            return value;
        }
        return value.substring(0, budget) + ELLIPSIS;
    }

    /**
     * {@code --vertical}: one {@code "column: value"} line per cell, in column order, values
     * never truncated, a blank line between rows and none after the last, then the count
     * footer. An empty result renders {@code "0 row(s)"} alone - this layout has no header row
     * of its own, since each row already carries its own column names beside its values, so
     * there is nothing to print when there are no rows.
     */
    private static String queryResultVertical(Outcome.QueryResult result) {
        StringBuilder text = new StringBuilder();
        List<String> columns = result.columns();
        for (Outcome.QueryRow row : result.rows()) {
            List<Outcome.FieldValue> cells = row.cells();
            for (int i = 0; i < columns.size(); i++) {
                text.append(columns.get(i)).append(": ").append(cells.get(i).value()).append('\n');
            }
            text.append('\n');
        }
        text.append(result.rows().size()).append(" row(s)");
        return text.toString();
    }

    private static Optional<String> confirmation(Options options, String text) {
        return options.quiet() ? Optional.empty() : Optional.of(text);
    }

    private static String fieldList(List<Outcome.FieldSpec> fields) {
        return fields.stream()
                .map(f -> f.name() + ": " + f.type())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    /**
     * A query's own parameter list, reversed from {@link #fieldList}'s "name: type" convention
     * to the raw DRL "type name" order, no colons - {@code (int minAge)}, not {@code (minAge:
     * int)}. Same {@code FieldSpec} data as {@link #fieldList}, a different pairing and
     * separator, kept as its own method rather than a flag on that one (two call shapes, not
     * one shape with a branch).
     */
    private static String queryParameterList(List<Outcome.FieldSpec> fields) {
        return fields.stream()
                .map(f -> f.type() + " " + f.name())
                .collect(Collectors.joining(", ", "(", ")"));
    }

    private static String rejected(Outcome.Rejected rejected, Options options) {
        StringBuilder text = new StringBuilder();
        for (Outcome.Diagnostic diagnostic : rejected.diagnostics()) {
            text.append(diagnosticBlock(diagnostic, options)).append('\n');
        }
        text.append("Snippet rejected. Rule base and working memory unchanged.");
        return text.toString();
    }

    /**
     * The execute path's own backstop. Unlike every other failure this renderer names, the cause
     * here was never anticipated by name: the message says so, invites a bug report, and - unlike
     * a fire failure - never claims anything about working-memory state, since an exception
     * escaping mid-operation can leave that in whatever state its own throw site left it in.
     */
    private static String commandUnavailable(Outcome.CommandUnavailable unavailable, Options options) {
        StringBuilder text = new StringBuilder("/" + unavailable.commandName() + " is not available here - "
                + unavailable.reason() + ".");
        String sessionName = unavailable.sessionAlias() != null
                ? unavailable.sessionAlias()
                : (unavailable.session() != null ? unavailable.session().toString() : null);
        if (sessionName != null) {
            text.append(" (session ").append(sessionName).append(')');
        }
        text.append(unavailable.availableInstead().isEmpty()
                ? " Nothing else is available on this session either."
                : " Available instead: " + String.join(", ", unavailable.availableInstead().stream()
                        .map(name -> "/" + name).toList()) + ".");
        return colorize(YELLOW, "Unavailable: " + text, options);
    }

    private static String internalError(Outcome.InternalError error, Options options) {
        String header = "Error: an internal error occurred processing: " + error.input()
                + " (" + error.cause().getClass().getSimpleName() + ": " + error.cause().getMessage()
                + ") - this is a bug, please report it.";
        return colorize(header, options) + stackTraceSuffix(error.cause(), options);
    }

    private static String diagnosticBlock(Outcome.Diagnostic diagnostic, Options options) {
        String header = "Error: " + diagnostic.message();
        StringBuilder block = new StringBuilder(colorize(header, options));

        // A missing sourceLine is DiagnosticMapper's own signal that the mapped line could
        // not be located in the snippet's own text - printing "at line N" here would claim an
        // invented position, so the message stands alone. A genuinely blank offending line
        // (the rare case both are simultaneously true) shares this fallback; accepted as a
        // minor, documented simplification.
        if (!diagnostic.sourceLine().isEmpty()) {
            block.append('\n').append("  at line ").append(diagnostic.line());
            block.append('\n').append("      ").append(diagnostic.sourceLine());
            if (diagnostic.column() != null) {
                block.append('\n').append("      ").repeat(" ", diagnostic.column() - 1).append('^');
            }
        }
        return block.toString();
    }

    private static String colorize(String text, Options options) {
        return colorize(RED, text, options);
    }

    /**
     * The shared wrapper every channel marker uses - a color when {@code colorEnabled}, the
     * bare text otherwise, so the marker itself (never the color alone) is what survives a
     * dumb terminal, a piped run, or {@code NO_COLOR}.
     */
    private static String colorize(String color, String text, Options options) {
        return options.colorEnabled() ? color + text + RESET : text;
    }

    /**
     * The error channel: every {@code isFailure()}-true outcome renders through this,
     * unifying the outcomes that carry no marker of their own with the ones that already
     * color themselves individually ({@code Rejected}/{@code TypeRedefinitionFailed}/{@code
     * FireFailed} through {@link #diagnosticBlock}, {@code EvalFailed} through its own call to
     * {@link #colorize(String, Options)} directly - left as is, already visually distinct).
     */
    private static String asError(String text, Options options) {
        return colorize(RED, "Error: " + text, options);
    }

    /**
     * The warning channel: every {@code Outcome.NoOp} - a pattern matching nothing, for
     * instance, is a warning, not an error. Still suppressed by {@code --quiet} through
     * {@link #confirmation}: a warning is not an error, and does not need to survive quiet
     * mode.
     */
    private static String asWarning(String text, Options options) {
        return colorize(YELLOW, "Warning: " + text, options);
    }

    /**
     * @param tableWidth the real terminal's width, never read by this class from a
     *         {@code Terminal} itself - {@code DrlShell} resolves it once, the same
     *         boundary already kept for {@code colorEnabled}
     * @param stackTraceOnRequest whether {@link #fireFailed}/{@link #agendaGroupFireFailed}
     *         append the thrown exception's own stack trace.
     */
    public record Options(boolean colorEnabled, boolean quiet, int tableWidth, boolean stackTraceOnRequest) {
        /** Every pre-existing call site keeps meaning exactly what it always meant - stackTraceOnRequest defaults false. */
        public Options(boolean colorEnabled, boolean quiet, int tableWidth) {
            this(colorEnabled, quiet, tableWidth, false);
        }
    }
}
