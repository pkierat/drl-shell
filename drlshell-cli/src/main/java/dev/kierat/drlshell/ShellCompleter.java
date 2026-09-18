package dev.kierat.drlshell;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jline.builtins.Completers;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;
import org.jline.reader.impl.DefaultParser;

import dev.kierat.drlshell.command.CommandOptions;
import dev.kierat.drlshell.command.OptionValues;
import dev.kierat.drlshell.command.ShellCommand;
import dev.kierat.drlshell.definitions.SnippetKind;
import dev.kierat.drlshell.definitions.SnippetStatus;
import dev.kierat.drlshell.definitions.Snippet;
import dev.kierat.drlshell.engine.DrlVocabulary;
import dev.kierat.drlshell.engine.RuleBaseInspector;
import dev.kierat.drlshell.memory.FieldDetail;
import dev.kierat.drlshell.spi.Connector;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.TypeDescriptor;

/**
 * {@code Tab} completion: command names, type names, field names, definition names
 * (query/rule/snippet) and filesystem paths, all from one {@link Completer} attached at the
 * single {@code LineReaderBuilder} call site ({@code DrlShell.runInteractive}).
 *
 * <p><b>Lives outside {@link Shell} on purpose.</b> Nothing below {@code Shell.execute} may
 * know a terminal exists - this class is driver-layer, JLine-aware, the same company
 * {@link InteractiveDriver}/{@link DrlShell} already keep. It reads {@link Shell} only
 * through plain, non-JLine accessors ({@code ruleBaseInspector()}, {@code factCodec()},
 * {@code snippetStore()}, {@code activeImportedTypeNames()}, {@code sessionClassLoader()},
 * {@code classpathEntries()},
 * {@code commandRegistry()}).
 *
 * <p><b>Self-filters by the prefix already typed, deliberately not JLine's own default
 * convention.</b> {@link Completer}'s own contract says a completer need not filter - the
 * {@code LineReader} sorts and filters candidates by whatever is already typed. This class does
 * it anyway: every candidate it returns already matches what the user typed so far, which is
 * what makes a direct, unit-level assertion on {@link #complete}'s returned candidates
 * meaningful regardless of how a real {@code LineReaderImpl} would additionally filter them.
 *
 * <p><b>Never calls {@link Shell#execute}, never mutates anything.</b> Every read below is a
 * plain getter or a local string scan; nothing here can fail for a malformed line, so this
 * class never throws - an unrecognized command, an unparsable argument, or a type this project
 * cannot resolve all fall through to "no candidates," the same "degrade, never throw" discipline
 * {@code RuleBaseInspector}'s own cast to {@code RuleImpl} already established.
 */
public final class ShellCompleter implements Completer {

    /** A leading {@code $N} handle id, and the whitespace separating it from the value slot. */
    private static final Pattern LEADING_HANDLE_ID = Pattern.compile("^\\$\\d+\\s+");

    private final Shell shell;

    public ShellCompleter(Shell shell) {
        this.shell = shell;
    }

    /**
     * The parser the interactive reader splits words with, and this completer aligns candidates
     * to. No escape characters: JLine's default escapes a candidate's spaces with {@code \} as it
     * inserts it, so choosing {@code name = } left {@code name\ =\ } on the line - and nothing in
     * this shell ever unescapes a line, so a completed path holding a space would have reached
     * {@code /open} with its backslash too. A line reaches {@code Shell.execute} as typed.
     */
    public static DefaultParser parser() {
        return new DefaultParser().escapeChars(new char[0]);
    }

    /**
     * Every candidate below is computed for the token it completes - {@code na} in
     * {@code /insert Person(na} - but JLine replaces, and filters by, its own word, which its
     * parser splits on whitespace only: {@code Person(na}. A candidate that does not start with
     * that word is dropped before the author sees it, so field completion after {@code Person(}
     * offered nothing in a real terminal from {@code US-33} on, while every test, calling this
     * method directly, passed. Each candidate's value is therefore prefixed with the part of
     * JLine's word that comes before the token, and keeps its own text as what is displayed.
     */
    @Override
    public void complete(LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        List<Candidate> forToken = new java.util.ArrayList<>();
        completeToken(reader, parsedLine, forToken);
        String word = parsedLine.word().substring(0, parsedLine.wordCursor());
        for (Candidate candidate : forToken) {
            candidates.add(alignedWithWord(candidate, word));
        }
    }

    /**
     * A candidate that continues the token - the trailing run of name characters before the
     * cursor - but not JLine's whole word gets the rest of the word in front of it. Any other
     * candidate is left as it is: a path completer returns every entry of a directory and relies
     * on JLine to drop those that do not match, and prefixing them would make every one match.
     */
    private static Candidate alignedWithWord(Candidate candidate, String word) {
        String value = candidate.value();
        int tokenStart = word.length();
        while (tokenStart > 0 && isTokenChar(word.charAt(tokenStart - 1))) {
            tokenStart--;
        }
        if (value.startsWith(word) || !value.startsWith(word.substring(tokenStart))) {
            return candidate;
        }
        return new Candidate(word.substring(0, tokenStart) + value, candidate.displ(),
                candidate.group(), candidate.descr(), candidate.suffix(), candidate.key(), candidate.complete());
    }

    /** A name character: an identifier's, or the {@code -} of a rule attribute such as {@code no-loop}. */
    private static boolean isTokenChar(char c) {
        return Character.isJavaIdentifierPart(c) || c == '-';
    }

    private void completeToken(LineReader reader, ParsedLine parsedLine, List<Candidate> candidates) {
        if (shell.hasLocalContent()) {
            TypeNameIndex.shared().track(shell.classpathEntries()); // queues work, never waits for it
        }
        String beforeCursor = parsedLine.line().substring(0, parsedLine.cursor());
        int slash = firstNonWhitespace(beforeCursor);
        if (slash < 0 || beforeCursor.charAt(slash) != '/') {
            completeDrl(beforeCursor, candidates);
            return;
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
        Optional<List<Candidate>> valueCandidates = completeOptionValue(commandName, argsSoFar);
        if (valueCandidates.isPresent()) {
            candidates.addAll(valueCandidates.get());
            return;
        }
        if (isTypingAnOption(argsSoFar)) {
            completeOptionName(commandName, argsSoFar, candidates);
            return;
        }
        switch (commandName) {
            case "help" -> completeHelpTarget(argsSoFar, candidates);
            case "!" -> candidates.addAll(completeHistoryIndices(shell, argsSoFar));
            case "edit" -> completeAnySnippetIds(argsSoFar, candidates);
            case "list" -> completeListArguments(argsSoFar, candidates);
            case "global" -> completeGlobalNames(argsSoFar, candidates);
            case "open" -> completePath(reader, argsSoFar, candidates);
            case "save" -> {
                if (argsSoFar.indexOf(' ') < 0) {
                    completePath(reader, argsSoFar, candidates);
                } else {
                    completeSaveIdArgument(argsSoFar, candidates);
                }
            }
            case "classpath" -> {
                if (argsSoFar.startsWith("add ")) {
                    String pathFragment = argsSoFar.substring("add ".length());
                    if (pathFragment.indexOf(' ') < 0) {
                        completePath(reader, pathFragment, candidates);
                    }
                } else if (argsSoFar.startsWith("remove ")) {
                    // The filesystem is the wrong source here: the only removable paths are the
                    // ones the session actually carries, and offering anything else invites a
                    // command that can only be refused.
                    completeClasspathEntries(argsSoFar.substring("remove ".length()), candidates);
                }
                // "/classpath" bare, or a subcommand not yet fully typed: no path position
                // exists yet to complete.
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
            case "insert", "facts", "delete", "update" ->
                    completeValueSlot(lastTopLevelSegment(patternSlotOf(argsSoFar)), candidates);
            case "set" -> completeSetArguments(argsSoFar, candidates);
            default -> { /* no completion source for this command */ }
        }
    }

    // ----------------------------------------------------------------------------------- options

    /**
     * {@code M25 d-before}: an option position is recognized by the token being typed starting
     * with {@code -}, for every command alike - ahead of, and never as an arm inside, the
     * per-command switch above. This is what makes option completion reach a command added
     * tomorrow with no change here.
     */
    private static boolean isTypingAnOption(String argsSoFar) {
        int lastSpace = argsSoFar.lastIndexOf(' ');
        String typedSoFar = lastSpace < 0 ? argsSoFar : argsSoFar.substring(lastSpace + 1);
        return typedSoFar.startsWith("-");
    }

    /**
     * {@code US-63}: every option {@code commandName} accepts ({@link CommandOptions#of}),
     * matching what has already been typed and not already present earlier on the line. A
     * command this registry does not recognize offers nothing, the same "degrade, never throw"
     * discipline every other arm here follows.
     */
    private void completeOptionName(String commandName, String argsSoFar, List<Candidate> candidates) {
        Optional<ShellCommand> command = shell.commandRegistry().find(commandName);
        if (command.isEmpty()) {
            return;
        }
        int lastSpace = argsSoFar.lastIndexOf(' ');
        String typedSoFar = lastSpace < 0 ? argsSoFar : argsSoFar.substring(lastSpace + 1);
        Set<String> alreadyPresent = lastSpace < 0
                ? Set.of()
                : new LinkedHashSet<>(Arrays.asList(argsSoFar.substring(0, lastSpace).split("\\s+")));
        for (String option : CommandOptions.of(command.get())) {
            if (!option.startsWith(typedSoFar) || alreadyPresent.contains(option)) {
                continue;
            }
            if (!isHonourable(option)) {
                continue;
            }
            candidates.add(new Candidate(option));
        }
    }

    /**
     * {@code US-63} sixth scenario, {@code d-available}: an option needing a {@link Primitive}
     * the addressed session declines is not offered. {@link Shell#engine()}'s own {@code
     * supports} is a lookup in the already-computed capability set (a local {@code
     * declared ∩ possible} for an attachment, unconditional {@code true} for {@code
     * LocalEngine}) - never a call that could round-trip, so this never disturbs {@code
     * US-33}'s "never blocks" promise.
     */
    private boolean isHonourable(String option) {
        return CommandOptions.primitiveFor(option).map(shell.engine()::supports).orElse(true);
    }

    // ------------------------------------------------------------------------------ option values

    /**
     * {@code US-64}, {@code d-value}: one table mapping an option, spelled with the separator its
     * own command accepts (space or {@code =}), to where its candidate values come from - rather
     * than {@code --mode}, {@code --after=}/{@code --before=}, {@code --connector} and
     * {@code --wait} each becoming a fifth, sixth, seventh and eighth hand-wired call site.
     * {@code --agenda-group} - the one case that already existed - moves onto this table too.
     *
     * <p><b>{@code --session} is deliberately not here.</b> Its own value source is {@code
     * SessionRegistry}, which no {@link Shell} - and so no {@link ShellCompleter} - ever holds;
     * {@link SessionAwareCompleter} offers it, in the identical single-flag-to-single-source
     * shape this table generalizes, over the one collaborator that actually has the data.
     */
    private static final Map<String, BiFunction<Shell, String, List<Candidate>>> VALUE_SOURCES = new LinkedHashMap<>();

    static {
        VALUE_SOURCES.put("--mode ", ShellCompleter::completeModeValues);
        VALUE_SOURCES.put("--after=", ShellCompleter::completeBoundaryOperationValues);
        VALUE_SOURCES.put("--before=", ShellCompleter::completeBoundaryOperationValues);
        VALUE_SOURCES.put("--connector ", ShellCompleter::completeConnectorNames);
        VALUE_SOURCES.put("--wait ", ShellCompleter::completeWaitValues);
        VALUE_SOURCES.put("--agenda-group ", ShellCompleter::completeAgendaGroupValues);
        VALUE_SOURCES.put("--rerun ", ShellCompleter::completeHistoryIndices);
    }

    /**
     * {@code commandName} must declare the option in its own {@link CommandOptions#of} for its
     * value source to be reached at all - otherwise a command that happens to have typed text
     * resembling another command's flag would offer that command's values.
     *
     * <p>Two shapes, since {@code =} and space are both real ({@code CLAUDE.md}, {@code
     * d-value}): a {@code --after=}/{@code --before=}-style option is glued to its value in one
     * token, so the token being typed must itself start with the flag; a space-separated one
     * (every other entry in {@link #VALUE_SOURCES}) is recognized by the <em>token before</em>
     * the one being typed being exactly the flag - never by scanning {@code argsSoFar} as a
     * whole, which would misfire on a command whose own positional argument happens to precede
     * the flag, e.g. {@code /connect <address> --mode}.
     */
    private Optional<List<Candidate>> completeOptionValue(String commandName, String argsSoFar) {
        Optional<ShellCommand> command = shell.commandRegistry().find(commandName);
        if (command.isEmpty()) {
            return Optional.empty();
        }
        Set<String> declaredOptions = CommandOptions.of(command.get());
        int lastSpace = argsSoFar.lastIndexOf(' ');
        String lastToken = lastSpace < 0 ? argsSoFar : argsSoFar.substring(lastSpace + 1);
        String tokenBeforeLast = lastSpace < 0 ? "" : lastToken(argsSoFar.substring(0, lastSpace));
        for (Map.Entry<String, BiFunction<Shell, String, List<Candidate>>> entry : VALUE_SOURCES.entrySet()) {
            String prefix = entry.getKey();
            String optionName = prefix.substring(0, prefix.length() - 1);
            if (!declaredOptions.contains(optionName)) {
                continue;
            }
            if (prefix.endsWith("=")) {
                if (lastToken.startsWith(prefix)) {
                    return Optional.of(entry.getValue().apply(shell, lastToken.substring(prefix.length())));
                }
            } else if (tokenBeforeLast.equals(optionName)) {
                return Optional.of(entry.getValue().apply(shell, lastToken));
            }
        }
        return Optional.empty();
    }

    /** The last whitespace-separated token of {@code text}, or {@code text} itself if it has none. */
    private static String lastToken(String text) {
        int lastSpace = text.lastIndexOf(' ');
        return lastSpace < 0 ? text : text.substring(lastSpace + 1);
    }

    /** {@code /connect --mode <TAB>}: the two spellings its own {@code syntax()} states, nothing more. */
    private static List<Candidate> completeModeValues(Shell shell, String typedSoFar) {
        List<Candidate> result = new ArrayList<>();
        for (String mode : OptionValues.modeValues()) {
            if (mode.startsWith(typedSoFar)) {
                result.add(new Candidate(mode));
            }
        }
        return result;
    }

    /** {@code --after=<TAB>} / {@code --before=<TAB>}: the five operation names, {@code BoundaryFlag}'s own spelling. */
    private static List<Candidate> completeBoundaryOperationValues(Shell shell, String typedSoFar) {
        List<Candidate> result = new ArrayList<>();
        for (String type : OptionValues.operationTypeNames()) {
            if (type.startsWith(typedSoFar)) {
                result.add(new Candidate(type));
            }
        }
        return result;
    }

    /** {@code --connector <TAB>}: every connector discovered at startup - never an attach, just a read. */
    private static List<Candidate> completeConnectorNames(Shell shell, String typedSoFar) {
        List<Candidate> result = new ArrayList<>();
        for (Connector connector : shell.connectors()) {
            if (connector.name().startsWith(typedSoFar)) {
                result.add(new Candidate(connector.name()));
            }
        }
        return result;
    }

    /** {@code --wait <TAB>}: {@code "forever"}, the one value that is not a duration - a duration is free text. */
    private static List<Candidate> completeWaitValues(Shell shell, String typedSoFar) {
        return "forever".startsWith(typedSoFar) ? List.of(new Candidate("forever")) : List.of();
    }

    /**
     * {@code --agenda-group <TAB>}: every distinct group name some rule declares - moved from its
     * own former hand-wired call site onto {@link #VALUE_SOURCES} unchanged in behaviour.
     */
    private static List<Candidate> completeAgendaGroupValues(Shell shell, String typedSoFar) {
        if (!shell.hasLocalContent()) {
            // T-11: no cached rule snapshot exists for an attachment - degrades to no
            // candidates rather than reaching ruleBaseInspector(), which would throw.
            return List.of();
        }
        List<Candidate> result = new ArrayList<>();
        LinkedHashSet<String> offered = new LinkedHashSet<>();
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            String group = rule.agendaGroup();
            if (group != null && group.startsWith(typedSoFar) && offered.add(group)) {
                result.add(new Candidate(group));
            }
        }
        return result;
    }

    /**
     * {@code --rerun <TAB>} ({@code US-64}) and {@code /! <TAB>} ({@code US-66}) read this one
     * source ({@code d-history}) rather than each inventing a history lookup: the indices {@code
     * HistoryStore} currently holds, each candidate's description showing the line it would
     * replay - offering the bare index alone would be unreadable at a prompt.
     */
    private static List<Candidate> completeHistoryIndices(Shell shell, String typedSoFar) {
        List<Candidate> result = new ArrayList<>();
        for (HistoryStore.Entry entry : shell.historyEntries()) {
            String index = String.valueOf(entry.sequenceNumber());
            if (index.startsWith(typedSoFar)) {
                result.add(new Candidate(index, index, null, entry.text(), null, null, true));
            }
        }
        return result;
    }

    /**
     * The entries currently on the session classpath, for {@code /classpath remove}. Read
     * through the same {@code RuleBase} accessor {@code /classpath}'s own listing uses, so a
     * completion can never offer an entry the command would then refuse.
     */
    private void completeClasspathEntries(String fragment, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            return; // T-11: no session classpath to read - /classpath itself is refused here too
        }
        for (String entry : shell.classpathEntries()) {
            if (entry.startsWith(fragment)) {
                candidates.add(new Candidate(entry));
            }
        }
    }

    /**
     * A value slot holds either notation (US-16). After {@code new} only the type name completes:
     * once its {@code (} is typed, what follows is constructor arguments, not {@code field = value}.
     */
    private void completeValueSlot(String slot, List<Candidate> candidates) {
        if (slot.startsWith("new ")) {
            String typeText = slot.substring("new ".length()).stripLeading();
            if (typeText.indexOf('(') < 0) {
                completeTypeName(typeText, candidates);
            }
            return;
        }
        completeTypeOrField(slot, candidates);
    }

    /** `/insert`'s own multi-fact syntax separates facts with a top-level `;` - only the last matters here. */
    private static String lastTopLevelSegment(String argsSoFar) {
        List<String> segments = dev.kierat.drlshell.memory.ValueText.splitTopLevel(argsSoFar, ';');
        return segments.isEmpty() ? argsSoFar : segments.get(segments.size() - 1).stripLeading();
    }

    /**
     * {@code argsSoFar} with the leading tokens that are not part of a type or field pattern
     * removed: a handle id and an {@code --all} flag.
     *
     * <p>Without this, the type/field completion was handed the whole argument and derived a type
     * name of {@code "$1 Person"} or {@code "--all Person"}, which matches no declared type - so
     * <b>every</b> completion after a handle id or an {@code --all} silently offered nothing.
     * Silently is the operative word: an empty candidate list is indistinguishable at the prompt
     * from "nothing matches what you typed".
     *
     * <p>Deliberately a small, positional strip rather than per-command argument parsing. This
     * class refuses to own an argument grammar - a command's argument is one opaque string until
     * its own collaborator parses it - and both tokens are recognizable without one. A handle id
     * is stripped only when a further token follows it, so {@code /update $1}, still being typed,
     * is left alone rather than treated as an empty value slot.
     */
    private static String patternSlotOf(String argsSoFar) {
        String remaining = argsSoFar.stripLeading();
        if (remaining.startsWith("--all ")) {
            remaining = remaining.substring("--all ".length()).stripLeading();
        }
        Matcher handleId = LEADING_HANDLE_ID.matcher(remaining);
        return handleId.find() ? remaining.substring(handleId.end()) : remaining;
    }

    // ----------------------------------------------------------------------------- DRL (US-37)

    /** Appended at the cursor: it survives masking only where the cursor is outside a literal or a comment. */
    private static final char CURSOR = 'x';

    private static final List<String> OPENING_KEYWORDS = java.util.Arrays.stream(SnippetKind.values())
            .map(kind -> kind.name().toLowerCase(java.util.Locale.ROOT))
            .toList();

    /** A pattern may follow these, inside their parentheses or after them on the line. */
    private static final List<String> PATTERN_KEYWORDS = List.of("not", "exists", "forall", "accumulate", "collect");

    /** The types a declared field may have without any import: the primitives and java.lang's. */
    private static final List<String> FIELD_TYPES = List.of(
            "boolean", "byte", "char", "short", "int", "long", "float", "double",
            "Boolean", "Byte", "Character", "Short", "Integer", "Long", "Float", "Double",
            "Number", "Object", "String");

    /**
     * A line that is not a command: the first word of a definition at a fresh prompt, or a line of
     * the definition already pending. Where the cursor stands is read from the pending text and
     * the line together, through {@code InputClassifier}'s own masking, so a keyword in a rule's
     * name, a string or a comment is never mistaken for structure, and the cursor inside one of
     * those completes nothing.
     */
    private void completeDrl(String beforeCursor, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            return; // a definition is refused on an attached session; offering one would advertise it
        }
        String pending = shell.pendingSnippetText().orElse("");
        String text = pending.isEmpty() ? beforeCursor : pending + "\n" + beforeCursor;
        String masked = InputClassifier.maskStringsCommentsAndTextBlocks(text + CURSOR);
        if (masked.charAt(masked.length() - 1) != CURSOR) {
            return; // inside a string, a text block or a comment
        }
        masked = masked.substring(0, masked.length() - 1);
        int tokenStart = masked.length();
        while (tokenStart > 0 && isTokenChar(masked.charAt(tokenStart - 1))) {
            tokenStart--;
        }
        String token = masked.substring(tokenStart);
        String before = masked.substring(0, tokenStart);
        String lineBefore = before.substring(before.lastIndexOf('\n') + 1);
        boolean lineStart = lineBefore.isBlank();

        if (before.isBlank()) {
            offerWords(OPENING_KEYWORDS, token, candidates);
            if (token.isEmpty()) {
                completeCommandName("", candidates);
            }
            return;
        }
        int firstLineEnd = before.indexOf('\n');
        switch (firstWord(before)) {
            case "rule" -> completeInRule(before, lineBefore, lineStart, firstLineEnd >= 0, token, candidates);
            case "query" -> {
                if (firstLineEnd >= 0) {
                    completeInConditions(before.substring(firstLineEnd), lineBefore, lineStart, "end", token, candidates);
                }
            }
            case "declare" -> completeInDeclaration(lineBefore, lineStart, firstLineEnd >= 0, token, candidates);
            case "import" -> completeImport(masked, candidates);
            default -> { /* a function body is Java; a global is one line */ }
        }
    }

    private void completeInRule(String before, String lineBefore, boolean lineStart, boolean pastFirstLine,
            String token, List<Candidate> candidates) {
        int when = lastWordIndex(before, "when");
        int then = lastWordIndex(before, "then");
        if (then > when) {
            if (lineStart) {
                offerWords(DrlVocabulary.CONSEQUENCE_ACTIONS, token, candidates);
                offerWords(List.of("end"), token, candidates);
            }
        } else if (when >= 0) {
            completeInConditions(before.substring(when + "when".length()), lineBefore, lineStart, "then", token,
                    candidates);
        } else if (lineStart && pastFirstLine) {
            offerWords(DrlVocabulary.RULE_ATTRIBUTES, token, candidates);
            offerWords(List.of("when"), token, candidates);
        }
    }

    /**
     * Inside an unclosed pattern's parentheses, its fields; a keyword's parentheses take a
     * pattern, so type names; at the start of a line, the condition keywords, the word that ends
     * the section, and type names; after a binding's {@code :} or a pattern keyword, type names.
     */
    private void completeInConditions(String region, String lineBefore, boolean lineStart, String closer,
            String token, List<Candidate> candidates) {
        java.util.Deque<Integer> open = new java.util.ArrayDeque<>();
        for (int i = 0; i < region.length(); i++) {
            char c = region.charAt(i);
            if (c == '(') {
                open.push(i);
            } else if (c == ')' && !open.isEmpty()) {
                open.pop();
            }
        }
        for (int paren : open) { // innermost first
            String owner = identifierBefore(region, paren);
            if (PATTERN_KEYWORDS.contains(owner)) {
                completeTypeName(token, candidates);
                return;
            }
            int found = candidates.size();
            completeFieldName(owner, token, List.of(), false, candidates);
            if (candidates.size() > found) {
                return;
            }
        }
        if (!open.isEmpty()) {
            return;
        }
        if (lineStart) {
            offerWords(DrlVocabulary.CONDITION_KEYWORDS, token, candidates);
            offerWords(List.of(closer), token, candidates);
            completeTypeName(token, candidates);
            return;
        }
        String trimmed = lineBefore.stripTrailing();
        if (trimmed.endsWith(":") || PATTERN_KEYWORDS.contains(lastWord(trimmed))) {
            completeTypeName(token, candidates);
        }
    }

    private void completeInDeclaration(String lineBefore, boolean lineStart, boolean pastFirstLine, String token,
            List<Candidate> candidates) {
        if (!pastFirstLine) {
            return;
        }
        if (lineStart) {
            offerWords(List.of("end"), token, candidates);
        } else if (lineBefore.contains(":")) {
            offerWords(FIELD_TYPES, token, candidates);
            completeTypeName(token, candidates);
        }
    }

    private static void offerWords(List<String> words, String token, List<Candidate> candidates) {
        for (String word : words) {
            if (word.startsWith(token)) {
                candidates.add(new Candidate(word));
            }
        }
    }

    private static String firstWord(String text) {
        String stripped = text.stripLeading();
        int end = 0;
        while (end < stripped.length() && isTokenChar(stripped.charAt(end))) {
            end++;
        }
        return stripped.substring(0, end);
    }

    private static String lastWord(String text) {
        int end = text.length();
        int start = end;
        while (start > 0 && isTokenChar(text.charAt(start - 1))) {
            start--;
        }
        return text.substring(start, end);
    }

    /** The identifier just before {@code index}, skipping whitespace - a pattern's type before its {@code (}. */
    private static String identifierBefore(String text, int index) {
        int end = index;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return lastWord(text.substring(0, end));
    }

    /** The last index of {@code word} standing alone in {@code masked}, or -1. */
    private static int lastWordIndex(String masked, String word) {
        int index = masked.length();
        while ((index = masked.lastIndexOf(word, index - 1)) >= 0) {
            boolean startsAlone = index == 0 || !isTokenChar(masked.charAt(index - 1));
            int end = index + word.length();
            boolean endsAlone = end == masked.length() || !isTokenChar(masked.charAt(end));
            if (startsAlone && endsAlone) {
                return index;
            }
            if (index == 0) {
                break;
            }
        }
        return -1;
    }

    // --------------------------------------------------------------------------------- paths

    private void completePath(LineReader reader, String pathFragment, List<Candidate> candidates) {
        Completers.FileNameCompleter fileNameCompleter = new Completers.FileNameCompleter();
        ParsedLine syntheticLine = new DefaultParser().parse(pathFragment, pathFragment.length());
        fileNameCompleter.complete(reader, syntheticLine, candidates);
    }

    // ------------------------------------------------------------------- type / field completion

    /**
     * Completes a type name or a field name: before the pattern's first unmatched {@code (}, a
     * type name is being typed; after it, a field name is. Reuses {@code ValueText}'s own
     * quote-aware scanners rather than a second parser.
     */
    private void completeTypeOrField(String patternText, List<Candidate> candidates) {
        int openParen = patternText.indexOf('(');
        if (openParen < 0) {
            completeTypeName(patternText.strip(), candidates);
            return;
        }
        String typeName = patternText.substring(0, openParen).strip();
        String body = patternText.substring(openParen + 1);
        List<String> segments = dev.kierat.drlshell.memory.ValueText.splitTopLevel(body, ',');
        String fieldPrefix = segments.isEmpty() ? "" : segments.get(segments.size() - 1).stripLeading();
        List<String> alreadyUsed = segments.subList(0, Math.max(0, segments.size() - 1)).stream()
                .map(ShellCompleter::fieldNameOf)
                .flatMap(Optional::stream)
                .toList();
        completeFieldName(typeName, fieldPrefix, alreadyUsed, true, candidates);
    }

    private static Optional<String> fieldNameOf(String segment) {
        int eq = segment.indexOf('=');
        return eq < 0 ? Optional.empty() : Optional.of(segment.substring(0, eq).strip());
    }

    /**
     * {@code T-11}: an attached session has no {@code RuleBaseInspector} to read ({@code
     * ruleBase()} throws for one, {@code D-attached}) - completion reads {@link
     * Shell#completionTypesSnapshot()} instead, the cache {@code SessionRouter} populated once
     * at attach time, never calling into {@link #shell}'s engine from here. A local session's
     * own path is unchanged: {@code ruleBaseInspector()} and imported names, read live, exactly
     * as {@code 1.1.0} did.
     */
    private void completeTypeName(String typedSoFar, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            for (TypeDescriptor type : shell.completionTypesSnapshot()) {
                if (type.name().startsWith(typedSoFar)) {
                    candidates.add(new Candidate(type.name()));
                }
            }
            return;
        }
        java.util.Set<String> offered = new java.util.LinkedHashSet<>();
        for (RuleBaseInspector.TypeAttributes type : shell.ruleBaseInspector().types()) {
            offered.add(type.name());
        }
        List<String> classpath = shell.classpathEntries();
        for (String fullyQualifiedName : shell.activeImportedTypeNames()) {
            if (fullyQualifiedName.endsWith(".*")) {
                // The classes a wildcard reaches, from the index (US-38): never a class loaded.
                String packageName = fullyQualifiedName.substring(0, fullyQualifiedName.length() - 2);
                offered.addAll(TypeNameIndex.shared().classesIn(packageName, classpath));
            } else {
                offered.add(simpleNameOf(fullyQualifiedName));
            }
        }
        for (String name : offered) {
            if (name.startsWith(typedSoFar)) {
                candidates.add(new Candidate(name));
            }
        }
    }

    /**
     * {@code import com.acme.pr}: the next segment of every package under what is typed, and the
     * classes of the package it names, from the session classpath and the JDK (US-38). A package
     * is not complete - a dot and more follow - so JLine adds no space after it.
     */
    private void completeImport(String typedLine, List<Candidate> candidates) {
        String afterKeyword = typedLine.stripLeading().substring("import".length());
        String qualified = afterKeyword.strip();
        if (!afterKeyword.startsWith(" ") || qualified.startsWith("static ") || qualified.contains(" ")) {
            return;
        }
        List<String> classpath = shell.classpathEntries();
        java.util.Set<String> segments = new java.util.TreeSet<>();
        for (String packageName : TypeNameIndex.shared().packagesStartingWith(qualified, classpath)) {
            int dot = packageName.indexOf('.', qualified.length());
            segments.add(dot < 0 ? packageName : packageName.substring(0, dot));
        }
        for (String segment : segments) {
            candidates.add(new Candidate(segment + ".", segment, null, null, null, null, false));
        }
        int lastDot = qualified.lastIndexOf('.');
        if (lastDot > 0) {
            String packageName = qualified.substring(0, lastDot);
            String classPrefix = qualified.substring(lastDot + 1);
            for (String simpleName : TypeNameIndex.shared().classesIn(packageName, classpath)) {
                if (simpleName.startsWith(classPrefix)) {
                    candidates.add(new Candidate(packageName + "." + simpleName));
                }
            }
        }
    }

    /**
     * {@code asAssignment}: {@code total = } for an {@code /insert} argument list, which assigns;
     * {@code total} for a pattern, which constrains.
     */
    private void completeFieldName(String typeName, String fieldPrefix, List<String> alreadyUsed,
            boolean asAssignment, List<Candidate> candidates) {
        if (!shell.hasLocalContent()) {
            shell.completionTypesSnapshot().stream()
                    .filter(type -> type.name().equals(typeName))
                    .findFirst()
                    .ifPresent(type -> {
                        for (FieldDescriptor field : type.fields()) {
                            offerField(field.name(), fieldPrefix, alreadyUsed, asAssignment, candidates);
                        }
                    });
            return;
        }
        Optional<RuleBaseInspector.TypeAttributes> declared = shell.ruleBaseInspector().types().stream()
                .filter(type -> type.name().equals(typeName))
                .findFirst();
        if (declared.isPresent()) {
            for (RuleBaseInspector.FieldAttribute field : declared.get().fields()) {
                offerField(field.name(), fieldPrefix, alreadyUsed, asAssignment, candidates);
            }
            return;
        }
        // A single-type import naming it, or else the first wildcard package holding a class of
        // that name - one named class loaded locally, never a package listed. Single-type imports
        // are tried first, as they take precedence in DRL and Java alike.
        shell.activeImportedTypeNames().stream()
                .sorted(java.util.Comparator.comparing((String fqn) -> fqn.endsWith(".*")))
                .map(fqn -> fqn.endsWith(".*") ? fqn.substring(0, fqn.length() - 1) + typeName : fqn)
                .filter(fqn -> simpleNameOf(fqn).equals(typeName))
                .map(fqn -> shell.factCodec().propertiesOf(fqn, shell.sessionClassLoader()))
                .filter(fields -> !fields.isEmpty())
                .findFirst()
                .ifPresent(fields -> {
                    for (FieldDetail field : fields) {
                        offerField(field.name(), fieldPrefix, alreadyUsed, asAssignment, candidates);
                    }
                });
    }

    private static void offerField(String fieldName, String fieldPrefix, List<String> alreadyUsed,
            boolean asAssignment, List<Candidate> candidates) {
        if (!fieldName.startsWith(fieldPrefix) || alreadyUsed.contains(fieldName)) {
            return;
        }
        if (asAssignment) {
            // Not complete: the value follows, so JLine must not add a space after "= ".
            candidates.add(new Candidate(fieldName + " = ", fieldName + " = ", null, null, null, null, false));
        } else {
            candidates.add(new Candidate(fieldName));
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
        if (!shell.hasLocalContent()) {
            return; // T-11: no cached rule snapshot exists yet - /rules itself needs local content too
        }
        for (RuleBaseInspector.RuleAttributes rule : shell.ruleBaseInspector().rules()) {
            if (rule.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(rule.name()));
            }
        }
    }

    // ------------------------------------------------------------------------------- /set

    /**
     * {@code US-65}: no space yet completes the setting's own name; past it, {@code name}'s own
     * declared value position - only while that value's own token is still being typed, never
     * once a further token follows it.
     */
    private void completeSetArguments(String argsSoFar, List<Candidate> candidates) {
        int space = argsSoFar.indexOf(' ');
        if (space < 0) {
            completeSettingName(argsSoFar, candidates);
            return;
        }
        String name = argsSoFar.substring(0, space);
        String typedValue = argsSoFar.substring(space + 1);
        if (typedValue.indexOf(' ') >= 0) {
            return; // a further token already follows the value - nothing left to complete
        }
        completeSettingValue(name, typedValue, candidates);
    }

    private void completeSettingName(String typedSoFar, List<Candidate> candidates) {
        for (String name : shell.settings().names()) {
            if (name.startsWith(typedSoFar)) {
                candidates.add(new Candidate(name));
            }
        }
    }

    /**
     * {@code d-type}: branches on {@code name}'s own declared {@code ValueType}, never on {@code
     * name} itself - no {@code default} arm, so a sixth {@code ValueType} fails the build here
     * rather than silently offering nothing for it.
     */
    private void completeSettingValue(String name, String typedSoFar, List<Candidate> candidates) {
        if (!shell.settings().has(name)) {
            return;
        }
        List<String> values = switch (shell.settings().typeOf(name)) {
            case ENUM -> shell.settings().enumValuesOf(name);
            case BOOLEAN -> List.of("true", "false");
            case WAIT -> List.of("forever");
            case INT, STRING -> List.of();
        };
        for (String value : values) {
            if (value.startsWith(typedSoFar)) {
                candidates.add(new Candidate(value));
            }
        }
    }

    // ---------------------------------------------------------------- US-66: bare-argument positions

    /** {@code /help <command>}: bare command names, exactly {@code completeCommandName}'s own vocabulary, no leading '/'. */
    private void completeHelpTarget(String typedSoFar, List<Candidate> candidates) {
        for (ShellCommand command : shell.commandRegistry().all()) {
            if (command.name().startsWith(typedSoFar)) {
                candidates.add(new Candidate(command.name(), command.name(), null, command.help(), null, null, true));
            }
        }
    }

    /**
     * {@code /edit [id]} and {@code /list <kind>|<id>}: every snippet id this store holds,
     * {@code snippetStore.byId}'s own whole-store reach - a superseded snippet is a legitimate
     * target for either command, unlike {@code /drop}'s and {@code /save}'s {@code ACTIVE}-only
     * acceptance ({@code d-vocab}: a snippet id is not one set, match each command's own).
     */
    private void completeAnySnippetIds(String typedSoFar, List<Candidate> candidates) {
        for (Snippet snippet : shell.snippetStore().all()) {
            String idText = String.valueOf(snippet.id().value());
            if (idText.startsWith(typedSoFar)) {
                candidates.add(new Candidate(idText, idText, null, snippet.verbatimSource(), null, null, true));
            }
        }
    }

    /** {@code /list <kind>|<id>}: the plural filter keywords {@code ListCommand} parses, and any snippet id, offered together. */
    private void completeListArguments(String typedSoFar, List<Candidate> candidates) {
        for (SnippetKind kind : SnippetKind.values()) {
            String keyword = kind.filterKeyword();
            if (keyword.startsWith(typedSoFar)) {
                candidates.add(new Candidate(keyword));
            }
        }
        completeAnySnippetIds(typedSoFar, candidates);
    }

    /**
     * {@code /save}'s own trailing {@code [<id> ...]} position, past the path - {@code
     * SaveCommand}'s own {@code ACTIVE}-only acceptance, an id already on the line not offered
     * again, the identical discipline {@code completeOptionName} already applies to options.
     */
    private void completeSaveIdArgument(String argsSoFar, List<Candidate> candidates) {
        int lastSpace = argsSoFar.lastIndexOf(' ');
        String typedSoFar = argsSoFar.substring(lastSpace + 1);
        Set<String> alreadyPresent = new LinkedHashSet<>(Arrays.asList(argsSoFar.substring(0, lastSpace).split("\\s+")));
        for (Snippet snippet : shell.snippetStore().all()) {
            if (snippet.status() != SnippetStatus.ACTIVE) {
                continue;
            }
            String idText = String.valueOf(snippet.id().value());
            if (idText.startsWith(typedSoFar) && !alreadyPresent.contains(idText)) {
                candidates.add(new Candidate(idText, idText, null, snippet.verbatimSource(), null, null, true));
            }
        }
    }

    /**
     * {@code /global <name>}: the session's own record of a still-declared global ({@code
     * SnippetStore}), never {@code Engine#globals()} - the identical {@code hasLocalContent()}
     * degradation {@link #completeRuleNames}/{@link #completeAgendaGroupValues} already make,
     * since the engine call is a round trip a real connector would make this block on.
     */
    private void completeGlobalNames(String typedSoFar, List<Candidate> candidates) {
        if (!shell.hasLocalContent() || typedSoFar.indexOf('=') >= 0) {
            return;
        }
        for (Snippet snippet : shell.snippetStore().activeByKind(SnippetKind.GLOBAL)) {
            if (snippet.definedName().startsWith(typedSoFar)) {
                candidates.add(new Candidate(snippet.definedName()));
            }
        }
    }

    /** {@code /drop <id> | <kind> <name>}: both documented forms, offered together. */
    private void completeDropTargets(String typedSoFar, List<Candidate> candidates) {
        List<Snippet> active = new ArrayList<>();
        for (SnippetKind kind : SnippetKind.values()) {
            for (Snippet snippet : shell.snippetStore().activeByKind(kind)) {
                active.add(snippet);
            }
        }
        for (Snippet snippet : active) {
            // The kind's label, not its enum name lowercased: /drop parses "<kind> <name>" by
            // label, and a declared type's label is "type", not "declare". The other five kinds
            // coincide either way.
            String kindNamePair = snippet.kind().label() + " " + snippet.definedName();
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
