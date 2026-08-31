package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jline.builtins.Completers;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;

import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FieldDetail;

/**
 * `Tab` completion (US-33, `docs/tasks/M7/us-33.adoc`): command names, type names, field names,
 * definition names (query/rule/snippet) and filesystem paths, all from one {@link Completer}
 * attached at the single `LineReaderBuilder` call site (`DrlShell.runInteractive`).
 *
 * <p><b>Lives outside {@link Shell} on purpose (`D-7`).</b> Nothing below {@code Shell.execute}
 * may know a terminal exists — this class is driver-layer, JLine-aware, the same company
 * {@link InteractiveDriver}/{@link DrlShell} already keep. It reads {@link Shell} only
 * through the plain, non-JLine accessors ({@code ruleBaseInspector()}, {@code factCodec()},
 * {@code snippetStore()}, {@code activeImportedTypeNames()}, {@code sessionClassLoader()},
 * {@code commandRegistry()}) US-33 added for exactly this purpose.
 *
 * <p><b>Self-filters by the prefix already typed, deliberately not JLine's own default
 * convention.</b> {@link Completer}'s own contract says a completer need not filter — the
 * {@code LineReader} sorts and filters candidates by whatever is already typed. This class does
 * it anyway: every candidate this class returns already matches what the user typed so far,
 * which is what makes {@code ShellCompleterTest}/`tab-completion.feature`'s own direct,
 * unit-level assertions on {@link #complete}'s returned candidates meaningful regardless of how
 * a real {@code LineReaderImpl} would additionally filter them.
 *
 * <p><b>Never calls {@link Shell#execute}, never mutates anything</b> — the story's own last
 * scenario ("completion never blocks... never mutates the session"). Every read below is a
 * plain getter or a local string scan; nothing here can fail for a malformed line, so this
 * class never throws — an unrecognized command, an unparsable argument, or a type this project
 * cannot resolve all fall through to "no candidates," the same "degrade, never throw" discipline
 * {@code RuleBaseInspector}'s own `C-15` cast already established.
 */
public final class ShellCompleter implements Completer {

    private final Shell shell;

    public ShellCompleter(Shell shell) {
        this.shell = shell;
    }

    @Override
    public void complete(LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        String beforeCursor = parsedLine.line().substring(0, parsedLine.cursor());
        int slash = firstNonWhitespace(beforeCursor);
        if (slash < 0 || beforeCursor.charAt(slash) != '/') {
            return; // only a /command context is completable — US-33's own stated scope
        }
        String afterSlash = beforeCursor.substring(slash + 1);
        int space = afterSlash.indexOf(' ');
        if (space < 0) {
            completeCommandName(afterSlash, candidates);
            return;
        }
        String commandName = afterSlash.substring(0, space);
        String argsSoFar = afterSlash.substring(space + 1);
        dispatchArgumentCompletion(reader, commandName, argsSoFar, candidates);
    }

    private static int firstNonWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    // --------------------------------------------------------------------------- command names

    private void completeCommandName(String typedSoFar, List<Candidate> candidates) {
        for (ShellCommand command : shell.commandRegistry().all()) {
            if (command.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate("/" + command.name(), "/" + command.name(),
                        null, command.help(), null, null, true));
            }
        }
    }

    // ------------------------------------------------------------------------ argument dispatch

    private void dispatchArgumentCompletion(LineReader reader, String commandName, String argsSoFar,
            List<Candidate> candidates) {
        switch (commandName) {
            case "open" -> completePath(reader, argsSoFar, candidates);
            case "save" -> {
                if (argsSoFar.indexOf(' ') < 0) {
                    completePath(reader, argsSoFar, candidates);
                }
            }
            case "classpath" -> {
                if (argsSoFar.startsWith("add ")) {
                    String pathFragment = argsSoFar.substring("add ".length());
                    if (pathFragment.indexOf(' ') < 0) {
                        completePath(reader, pathFragment, candidates);
                    }
                }
                // "/classpath" bare, or "/classpath a..." with "add" not yet fully typed: no
                // path position exists yet to complete (docs/tasks/M7/us-33.adoc task T3).
            }
            case "query" -> {
                if (argsSoFar.indexOf('(') >= 0) {
                    completeTypeOrField(argsSoFar, candidates);
                } else {
                    completeActiveNames(SnippetKind.QUERY, argsSoFar, candidates);
                }
            }
            case "rules" -> completeRuleNames(argsSoFar, candidates);
            case "drop" -> completeDropTargets(argsSoFar, candidates);
            case "insert", "facts", "delete", "update" -> completeTypeOrField(lastTopLevelSegment(argsSoFar), candidates);
            // US-22: the seam docs/tasks/M7/us-33.adoc's own task T1/T5 left named and empty —
            // filled in now that /fire --agenda-group exists.
            case "fire" -> completeAgendaGroupNames(argsSoFar, candidates);
            default -> { /* no completion source for this command */ }
        }
    }

    /** `/insert`'s own multi-fact syntax separates facts with a top-level `;` — only the last matters here. */
    private static String lastTopLevelSegment(String argsSoFar) {
        List<String> segments = dev.kierat.drlshell.memory.FactCodec.splitTopLevel(argsSoFar, ';');
        return segments.isEmpty() ? argsSoFar : segments.get(segments.size() - 1).stripLeading();
    }

    // --------------------------------------------------------------------------------- paths

    private void completePath(LineReader reader, String pathFragment, List<Candidate> candidates) {
        Completers.FileNameCompleter fileNameCompleter = new Completers.FileNameCompleter();
        ParsedLine syntheticLine = new DefaultParser().parse(pathFragment, pathFragment.length());
        fileNameCompleter.complete(reader, syntheticLine, candidates);
    }

    // ------------------------------------------------------------------- type / field completion

    /**
     * "Complete a type name" / "Complete a field name" (US-33's own two hardest scenarios):
     * before the pattern's first unmatched `(`, a type name is being typed; after it, a field
     * name is. Reuses {@code FactCodec}'s own quote-aware scanners rather than a second parser.
     */
    private void completeTypeOrField(String patternText, List<Candidate> candidates) {
        int openParen = patternText.indexOf('(');
        if (openParen < 0) {
            completeTypeName(patternText.strip(), candidates);
            return;
        }
        String typeName = patternText.substring(0, openParen).strip();
        String body = patternText.substring(openParen + 1);
        List<String> segments = dev.kierat.drlshell.memory.FactCodec.splitTopLevel(body, ',');
        String fieldPrefix = segments.isEmpty() ? "" : segments.get(segments.size() - 1).stripLeading();
        List<String> alreadyUsed = segments.subList(0, Math.max(0, segments.size() - 1)).stream()
                .map(ShellCompleter::fieldNameOf)
                .flatMap(Optional::stream)
                .toList();
        completeFieldName(typeName, fieldPrefix, alreadyUsed, candidates);
    }

    private static Optional<String> fieldNameOf(String segment) {
        int eq = segment.indexOf('=');
        return eq < 0 ? Optional.empty() : Optional.of(segment.substring(0, eq).strip());
    }

    private void completeTypeName(String typedSoFar, List<Candidate> candidates) {
        for (RuleBaseInspector.TypeAttributes type : shell.ruleBaseInspector().types()) {
            if (type.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(type.name()));
            }
        }
        for (String fullyQualifiedName : shell.activeImportedTypeNames()) {
            String simpleName = simpleNameOf(fullyQualifiedName);
            if (simpleName.startsWith(typedSoFar)) {
                candidates.add(new Candidate(simpleName));
            }
        }
    }

    private void completeFieldName(String typeName, String fieldPrefix, List<String> alreadyUsed,
            List<Candidate> candidates) {
        Optional<RuleBaseInspector.TypeAttributes> declared = shell.ruleBaseInspector().types().stream()
                .filter(type -> type.name().equals(typeName))
                .findFirst();
        if (declared.isPresent()) {
            for (RuleBaseInspector.FieldAttribute field : declared.get().fields()) {
                offerField(field.name(), fieldPrefix, alreadyUsed, candidates);
            }
            return;
        }
        shell.activeImportedTypeNames().stream()
                .filter(fqn -> simpleNameOf(fqn).equals(typeName))
                .findFirst()
                .ifPresent(fqn -> {
                    for (FieldDetail field : shell.factCodec().propertiesOf(fqn, shell.sessionClassLoader())) {
                        offerField(field.name(), fieldPrefix, alreadyUsed, candidates);
                    }
                });
    }

    private static void offerField(String fieldName, String fieldPrefix, List<String> alreadyUsed,
            List<Candidate> candidates) {
        if (fieldName.startsWith(fieldPrefix) && !alreadyUsed.contains(fieldName)) {
            candidates.add(new Candidate(fieldName + " = "));
        }
    }

    private static String simpleNameOf(String fullyQualifiedName) {
        int lastDot = fullyQualifiedName.lastIndexOf('.');
        return lastDot < 0 ? fullyQualifiedName : fullyQualifiedName.substring(lastDot + 1);
    }

    // ------------------------------------------------------------------------ definition names

    private void completeActiveNames(SnippetKind kind, String typedSoFar, List<Candidate> candidates) {
        for (Snippet snippet : shell.snippetStore().activeByKind(kind)) {
            if (snippet.definedName().startsWith(typedSoFar)) {
                candidates.add(new Candidate(snippet.definedName()));
            }
        }
    }

    private void completeRuleNames(String typedSoFar, List<Candidate> candidates) {
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            if (rule.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(rule.name()));
            }
        }
    }

    private static final String AGENDA_GROUP_FLAG = "--agenda-group ";

    /** {@code /fire --agenda-group <g>} (US-22): every distinct group name some rule declares. */
    private void completeAgendaGroupNames(String argsSoFar, List<Candidate> candidates) {
        if (!argsSoFar.startsWith(AGENDA_GROUP_FLAG)) {
            return;
        }
        String typedSoFar = argsSoFar.substring(AGENDA_GROUP_FLAG.length());
        java.util.LinkedHashSet<String> offered = new java.util.LinkedHashSet<>();
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            String group = rule.agendaGroup();
            if (group != null && group.startsWith(typedSoFar) && offered.add(group)) {
                candidates.add(new Candidate(group));
            }
        }
    }

    /** `/drop <id> | <kind> <name>` (US-27): both documented forms, offered together. */
    private void completeDropTargets(String typedSoFar, List<Candidate> candidates) {
        List<Snippet> active = new ArrayList<>();
        for (SnippetKind kind : SnippetKind.values()) {
            for (Snippet snippet : shell.snippetStore().activeByKind(kind)) {
                active.add(snippet);
            }
        }
        for (Snippet snippet : active) {
            String kindNamePair = snippet.kind().name().toLowerCase(java.util.Locale.ROOT) + " " + snippet.definedName();
            if (kindNamePair.startsWith(typedSoFar)) {
                candidates.add(new Candidate(kindNamePair));
            }
            String idText = String.valueOf(snippet.id().value());
            if (snippet.status() == SnippetStatus.ACTIVE && idText.startsWith(typedSoFar)) {
                candidates.add(new Candidate(idText));
            }
        }
    }
}
