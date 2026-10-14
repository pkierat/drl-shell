package dev.kierat.drlshell.engine;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The session classpath: one append-only {@code URLClassLoader}, shared by every generation of
 * the rule base, so a POJO loaded from the user's own classpath is never reloaded and facts of
 * that type never go stale for a reason unrelated to their own definition.
 *
 * <p>The subclass exists for two reasons only. {@code URLClassLoader.addURL} is
 * {@code protected}, so appending needs one; and {@code getURLs()} answers in URL form, while
 * every caller here - {@code /classpath}'s listing, the duplicate check, the confirmation
 * message - wants the resolved absolute path the user can recognize. {@link #entries} keeps
 * those in resolution order.
 *
 * <p><b>Append-only is a decision, not an oversight, and it has a real cost.</b> An appended
 * entry can stop resources that had already built from compiling - a rival class with the same
 * binary name as a declared type - and it cannot be withdrawn afterwards. That is why {@code
 * ClasspathCommand} proves an entry harmless in a candidate rule base ({@link
 * RuleBase#probeWith}) before ever calling {@link #append}, and why {@code /reset} is the
 * documented recovery path rather than a convenience.
 *
 * <p>Deliberately does <em>not</em> load declared types. Those are generated into the
 * engine's own {@code DefaultInternalTypesClassLoader} and an application-level
 * {@code URLClassLoader} cannot load them at all - see {@link RuleBase#declaredTypeClassLoader}.
 */
public final class SessionClassLoader extends URLClassLoader {

    private final List<Path> entries = new ArrayList<>();

    public SessionClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
    }

    /**
     * Appends {@code entry}, resolved to an absolute, normalized path. Returns {@code false}
     * for an entry already present - a second copy would change nothing but would make
     * {@code /classpath}'s listing lie about resolution order.
     *
     * @throws IllegalArgumentException if the path does not exist. Callers check first and
     *     report it properly; this is the backstop, since an entry that is not there cannot be
     *     removed once appended either.
     */
    public boolean append(Path entry) {
        Path resolved = entry.toAbsolutePath().normalize();
        if (!Files.exists(resolved)) {
            throw new IllegalArgumentException("no such classpath entry: " + resolved);
        }
        if (entries.contains(resolved)) {
            return false;
        }
        addURL(toUrl(resolved));
        entries.add(resolved);
        return true;
    }

    /** Every entry appended so far, resolved and absolute, in resolution order. */
    public List<String> entries() {
        return entries.stream().map(Path::toString).toList();
    }

    /**
     * Whether this loader has defined {@code binaryName}. What lets a test prove that Tab completion
     * offered a class without loading it ({@code US-38}): a static initializer that did not run
     * says less, since a class can be loaded without being initialized.
     */
    public boolean hasLoaded(String binaryName) {
        return findLoadedClass(binaryName) != null;
    }

    /** Whether {@code entry} - resolved the same way {@link #append} resolves it - is already present. */
    public boolean contains(Path entry) {
        return entries.contains(entry.toAbsolutePath().normalize());
    }

    /**
     * A throwaway classloader carrying everything this one carries plus {@code candidate},
     * over the same parent - what {@link RuleBase#probeWith} builds against so that an entry
     * can be proved harmless before {@link #append} makes it permanent. Never appended to,
     * never handed to a {@code KieContainer}, and closed by its caller.
     */
    public URLClassLoader withCandidate(Path candidate) {
        return withCandidates(List.of(candidate));
    }

    /**
     * As {@link #withCandidate}, for several entries probed together - what makes a batch one
     * question with one answer. The candidates follow this loader's own entries in the order
     * given, which is the order {@link #append} would give them.
     */
    public URLClassLoader withCandidates(List<Path> candidates) {
        List<Path> combined = new ArrayList<>(entries);
        candidates.forEach(candidate -> combined.add(candidate.toAbsolutePath().normalize()));
        return new URLClassLoader(
                combined.stream().map(SessionClassLoader::toUrl).toArray(URL[]::new), getParent());
    }

    /**
     * A throwaway classloader carrying everything this one carries <em>except</em>
     * {@code entry}, over the same parent - the mirror of {@link #withCandidate}, and what
     * {@code /classpath remove} (US-52) builds so a narrower classpath can be proved harmless
     * before anything live is replaced.
     *
     * <p><b>This is a question, never a withdrawal.</b> An entry appended to a live loader
     * cannot be taken out of it ({@code C-18}), which is why a removal is a rule-base
     * <em>generation replacement</em> rather than a subtraction: the candidate this returns
     * describes the classpath the next generation would have, and this loader is left exactly
     * as it was either way. Never appended to, never handed to a {@code KieContainer}, and
     * closed by its caller.
     *
     * <p>{@code entry} is resolved the same way {@link #append} and {@link #contains} resolve
     * theirs, so a relative or unnormalized path names the same entry it would there. An entry
     * this loader does not carry simply matches nothing - callers check first and report it
     * properly, exactly as they do for {@link #append}.
     */
    public URLClassLoader without(Path entry) {
        Path resolved = entry.toAbsolutePath().normalize();
        return new URLClassLoader(
                entries.stream()
                        .filter(present -> !present.equals(resolved))
                        .map(SessionClassLoader::toUrl)
                        .toArray(URL[]::new),
                getParent());
    }

    /**
     * A directory entry's URL must end in {@code /} or {@code URLClassLoader} treats it as a
     * jar and silently resolves nothing from it. {@code Path.toUri()} appends the slash for a
     * directory that exists - which {@link #append} has already checked - but it is asserted
     * here rather than trusted, because the failure mode is invisible: no error, just a class
     * that never resolves.
     */
    private static URL toUrl(Path resolved) {
        try {
            String uri = resolved.toUri().toString();
            if (Files.isDirectory(resolved) && !uri.endsWith("/")) {
                uri = uri + "/";
            }
            return java.net.URI.create(uri).toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("cannot use as a classpath entry: " + resolved, e);
        }
    }
}
