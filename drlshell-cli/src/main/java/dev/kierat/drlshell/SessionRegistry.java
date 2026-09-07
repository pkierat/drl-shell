package dev.kierat.drlshell;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.command.CommandAvailability;
import dev.kierat.drlshell.spi.Engine;

/**
 * Every session this shell holds - local for now, attached from {@code US-42} - plus which one
 * is current. {@code Q-19}'s own {@code D-1}: a session <em>is</em> a {@link Shell}; this class
 * is the new code beside it that owns the map, the current target and the alias grammar, so
 * every per-session invariant ({@code $N}, the snippet store, the pending buffer, the pending
 * confirmation) holds by construction - it is a field of a different {@link Shell} than any
 * other session's, never a shared collection this class or anyone else has to scope by hand.
 *
 * <p>Every {@link Shell} this registry creates shares one {@link ShellContext} - one history,
 * one set of settings, one editor invoker, one confirmations flag - which is the point of
 * {@code T-1}'s own hoist.
 *
 * <p><b>Creating a session never changes which one is current.</b> {@code /connect}'s own
 * illustrative transcript in {@code docs/epic-g-q19-many-live-sessions.adoc} is explicit: after
 * attaching a second session, the shell is still addressing the first - comparison is the reason
 * to attach at all, and it needs both sides addressable without losing either. Only
 * {@link #switchTo} moves the current target.
 *
 * <p><b>Closing the current target moves it to the most recently used survivor</b> - not
 * created-most-recently, <em>switched-to</em> most recently, since creating a session is
 * deliberately not a switch. A session nothing ever switched to is still a valid fallback if it
 * is the only survivor left.
 */
public final class SessionRegistry implements AutoCloseable {

    /** {@code D-4}: the first session's fixed alias. */
    public static final String INITIAL_ALIAS = "local";

    private static final String RESERVED_START_CHARACTERS = "#$-/";
    private static final Pattern ALL_DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern ALIAS_GRAMMAR = Pattern.compile("[A-Za-z][\\w-]*");

    private final Supplier<Set<String>> reservedWords;
    private final ShellContext context = new ShellContext();
    private final Map<SessionId, Shell> sessions = new LinkedHashMap<>();
    private final Map<SessionId, String> aliases = new LinkedHashMap<>();
    // Front = most recently switched-to. Never touched by create() - see class Javadoc.
    private final Deque<SessionId> recency = new ArrayDeque<>();
    private long nextId = 1;
    private SessionId current;

    /**
     * {@code reservedWords} is read fresh on every alias validation, never captured as a
     * {@code Set} at construction - {@code T-3}'s own {@code /session} supplies its own
     * subcommand names this way, so a subcommand added later cannot leave a stale list behind
     * here (the same discipline {@code D-3}/{@code D-4} both name, and {@code ScriptRunner}'s own
     * note in {@code CLAUDE.md} is the defect shape it avoids).
     */
    public SessionRegistry(Supplier<Set<String>> reservedWords) {
        this.reservedWords = reservedWords;
        this.current = createUnchecked(INITIAL_ALIAS);
        recency.addFirst(current);
    }

    /** One live session, as {@code /session}'s own listing shows it. */
    public record Entry(SessionId id, Optional<String> alias, Shell shell, boolean current) {}

    /** Every live session, oldest first, with which one is current. */
    public List<Entry> list() {
        List<Entry> result = new ArrayList<>(sessions.size());
        for (Map.Entry<SessionId, Shell> e : sessions.entrySet()) {
            SessionId id = e.getKey();
            result.add(new Entry(id, Optional.ofNullable(aliases.get(id)), e.getValue(), id.equals(current)));
        }
        return result;
    }

    public int size() {
        return sessions.size();
    }

    /** The one {@link ShellContext} every session this registry holds shares - {@code SessionRouter}'s own seam. */
    ShellContext context() {
        return context;
    }

    public SessionId current() {
        return current;
    }

    public Shell currentShell() {
        return sessions.get(current);
    }

    public Optional<Shell> shellOf(SessionId id) {
        return Optional.ofNullable(sessions.get(id));
    }

    public Optional<String> aliasOf(SessionId id) {
        return Optional.ofNullable(aliases.get(id));
    }

    /**
     * {@code id|alias} as typed: a token of only digits (an optional leading {@code #}) is
     * read as an id; anything else is looked up as an alias, case-insensitively - these are
     * typed. Empty if the token names no live session.
     */
    public Optional<SessionId> resolve(String token) {
        String candidate = token.startsWith("#") ? token.substring(1) : token;
        if (ALL_DIGITS.matcher(candidate).matches()) {
            try {
                SessionId id = new SessionId(Long.parseLong(candidate));
                return sessions.containsKey(id) ? Optional.of(id) : Optional.empty();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        for (Map.Entry<SessionId, String> e : aliases.entrySet()) {
            if (e.getValue().equalsIgnoreCase(token)) {
                return Optional.of(e.getKey());
            }
        }
        return Optional.empty();
    }

    /** What creating or renaming a session may answer: the alias grammar, refused by name. */
    public sealed interface AliasResult {
        record Valid() implements AliasResult {}

        record Refused(String reason) implements AliasResult {}
    }

    /**
     * {@code D-4}'s alias grammar, checked before anything is created, renamed or connected:
     * refused when the alias is empty, starts with a character reserved for something else
     * ({@code #} an id, {@code $} a fact id, {@code -} a flag, {@code /} a command), is all
     * digits (indistinguishable from a bare id), does not otherwise match
     * {@code [A-Za-z][\w-]*}, names a reserved word {@code reservedWords} supplies, or
     * duplicates a live alias - the last three checks case-insensitive, since aliases are typed.
     */
    public AliasResult validateAlias(String alias) {
        return validateAlias(alias, null);
    }

    /**
     * {@code excluding} is the session being renamed, if any - its own current alias is not a
     * duplicate of itself, which is what lets {@code /session rename api api} succeed rather
     * than being refused against its own prior name.
     */
    private AliasResult validateAlias(String alias, @Nullable SessionId excluding) {
        if (alias.isEmpty()) {
            return new AliasResult.Refused("an alias may not be empty");
        }
        char first = alias.charAt(0);
        if (RESERVED_START_CHARACTERS.indexOf(first) >= 0) {
            return new AliasResult.Refused(
                    "an alias may not start with '" + first + "' - that character is reserved");
        }
        if (ALL_DIGITS.matcher(alias).matches()) {
            return new AliasResult.Refused(
                    "an alias may not be all digits - it would be indistinguishable from a session id");
        }
        if (!ALIAS_GRAMMAR.matcher(alias).matches()) {
            return new AliasResult.Refused(
                    "an alias must start with a letter and contain only letters, digits, '_' or '-'");
        }
        String lower = alias.toLowerCase(Locale.ROOT);
        for (String reserved : reservedWords.get()) {
            if (reserved.toLowerCase(Locale.ROOT).equals(lower)) {
                return new AliasResult.Refused("\"" + alias + "\" is a /session subcommand name");
            }
        }
        for (Map.Entry<SessionId, String> existing : aliases.entrySet()) {
            if (!existing.getKey().equals(excluding) && existing.getValue().toLowerCase(Locale.ROOT).equals(lower)) {
                return new AliasResult.Refused("\"" + alias + "\" is already in use");
            }
        }
        return new AliasResult.Valid();
    }

    /** What {@link #create} answers: the new session's id, or a refused alias's own reason. */
    public sealed interface CreateResult {
        record Created(SessionId id) implements CreateResult {}

        record Refused(String reason) implements CreateResult {}
    }

    /**
     * A new, empty local session - no definitions, no facts, no classpath entries of its own
     * ({@code US-55}'s own "Start a second local session" scenario) - sharing this registry's
     * one {@link ShellContext}. Never changes {@link #current} - see the class Javadoc.
     */
    public CreateResult create(Optional<String> alias) {
        if (alias.isPresent()) {
            AliasResult validated = validateAlias(alias.get());
            if (validated instanceof AliasResult.Refused refused) {
                return new CreateResult.Refused(refused.reason());
            }
        }
        SessionId id = createUnchecked(alias.orElse(null));
        return new CreateResult.Created(id);
    }

    private SessionId createUnchecked(@Nullable String alias) {
        SessionId id = new SessionId(nextId++);
        sessions.put(id, new Shell(context));
        if (alias != null) {
            aliases.put(id, alias);
        }
        return id;
    }

    /**
     * D-attached (T-7, M18), {@code US-42}'s first four scenarios: a new, attached session -
     * {@link Shell#hasLocalContent()} answers {@code false} for it - sharing this registry's one
     * {@link ShellContext}, addressing {@code engine} exactly the way {@code /connect} attached
     * it. Same alias grammar as {@link #create}, and the identical "never changes {@link
     * #current}" rule: attaching adds a session, it does not take one over ({@code Q-19} closed
     * while `US-42` was still unimplemented, and that is the amendment this method already
     * reflects - there was never a version of this class that switched on attach).
     */
    public CreateResult attach(Optional<String> alias, Engine engine, CommandAvailability.ModeContext modeContext) {
        if (alias.isPresent()) {
            AliasResult validated = validateAlias(alias.get());
            if (validated instanceof AliasResult.Refused refused) {
                return new CreateResult.Refused(refused.reason());
            }
        }
        SessionId id = new SessionId(nextId++);
        sessions.put(id, new Shell(context, engine, modeContext));
        alias.ifPresent(a -> aliases.put(id, a));
        return new CreateResult.Created(id);
    }

    /** Moves the current target - a no-op reselect of the same id is still a valid switch. */
    public boolean switchTo(SessionId id) {
        if (!sessions.containsKey(id)) {
            return false;
        }
        current = id;
        recency.remove(id);
        recency.addFirst(id);
        return true;
    }

    /** What {@link #close} answers: which id closed and, if it was current, the new current. */
    public sealed interface CloseResult {
        record Closed(SessionId id, Optional<SessionId> newCurrent) implements CloseResult {}

        record Refused(String reason) implements CloseResult {}
    }

    /**
     * Releases one session's rule base ({@code C-21} - a discarded session must be closed, not
     * dropped) and forgets its alias. Refused for the last remaining session - a shell always
     * has one. If the closed session was current, the new current is the most recently
     * <em>switched-to</em> survivor, falling back to any remaining session (insertion order) if
     * none was ever switched to.
     */
    public CloseResult close(SessionId id) {
        Shell shell = sessions.get(id);
        if (shell == null) {
            return new CloseResult.Refused("no live session " + id);
        }
        if (sessions.size() == 1) {
            return new CloseResult.Refused("a shell always has a session");
        }
        sessions.remove(id);
        aliases.remove(id);
        recency.remove(id);
        shell.close();
        if (!id.equals(current)) {
            return new CloseResult.Closed(id, Optional.empty());
        }
        current = recency.peekFirst();
        if (current == null) {
            current = sessions.keySet().iterator().next();
        }
        return new CloseResult.Closed(id, Optional.of(current));
    }

    /** What {@link #rename} answers: the renamed session's own new alias, or a refusal. */
    public sealed interface RenameResult {
        record Renamed(SessionId id, String alias) implements RenameResult {}

        record Refused(String reason) implements RenameResult {}
    }

    public RenameResult rename(SessionId id, String newAlias) {
        if (!sessions.containsKey(id)) {
            return new RenameResult.Refused("no live session " + id);
        }
        AliasResult validated = validateAlias(newAlias, id);
        if (validated instanceof AliasResult.Refused refused) {
            return new RenameResult.Refused(refused.reason());
        }
        aliases.put(id, newAlias);
        return new RenameResult.Renamed(id, newAlias);
    }

    /** Every live session's rule base, released ({@code C-21}) - {@code /exit}'s own call. */
    @Override
    public void close() {
        for (Shell shell : sessions.values()) {
            shell.close();
        }
    }
}
