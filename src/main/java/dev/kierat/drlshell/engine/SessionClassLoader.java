package dev.kierat.drlshell.engine;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The session classpath (solution-design.adoc D-11): one append-only {@code URLClassLoader},
 * shared by every generation of the rule base, so a POJO loaded from the user's own classpath
 * is never reloaded and facts of that type never go stale for a reason unrelated to their own
 * definition.
 *
 * <p>The subclass exists for two reasons only. {@code URLClassLoader.addURL} is
 * {@code protected}, so appending needs one; and {@code getURLs()} answers in URL form, while
 * every caller here — {@code /classpath}'s listing, the duplicate check, the confirmation
 * message — wants the resolved absolute path the user can recognize. {@link #entries} keeps
 * those in resolution order.
 *
 * <p><b>Append-only is a decision, not an oversight, and it has a cost D-11 did not
 * originally know about (C-18).</b> An appended entry can stop resources that had already
 * built from compiling — a rival class with the same binary name as a declared type — and it
 * cannot be withdrawn afterwards. That is why {@code ClasspathCommand} proves an entry
 * harmless in a candidate rule base ({@link RuleBase#probeWith}) before ever calling
 * {@link #append}, and why {@code /reset} is the documented recovery path rather than a
 * convenience.
 *
 * <p>Deliberately does <em>not</em> load declared types. Those are generated into the
 * engine's own {@code DefaultInternalTypesClassLoader} and an application-level
 * {@code URLClassLoader} cannot load them at all (D-11's own correction, D-15) — see
 * {@link RuleBase#declaredTypeClassLoader}.
 */
public final class SessionClassLoader extends URLClassLoader {

    private final List<Path> entries = new ArrayList<>();

    public SessionClassLoader(ClassLoader parent) {
        super(new URL[0], parent);
    }

    /**
     * Appends {@code entry}, resolved to an absolute, normalized path. Returns {@code false}
     * for an entry already present — a second copy would change nothing but would make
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

    /** Whether {@code entry} — resolved the same way {@link #append} resolves it — is already present. */
    public boolean contains(Path entry) {
        return entries.contains(entry.toAbsolutePath().normalize());
    }

    /**
     * A throwaway classloader carrying everything this one carries plus {@code candidate},
     * over the same parent — what {@link RuleBase#probeWith} builds against so that an entry
     * can be proved harmless before {@link #append} makes it permanent (C-18). Never appended
     * to, never handed to a {@code KieContainer}, and closed by its caller.
     */
    public URLClassLoader withCandidate(Path candidate) {
        List<Path> combined = new ArrayList<>(entries);
        combined.add(candidate.toAbsolutePath().normalize());
        return new URLClassLoader(
                combined.stream().map(SessionClassLoader::toUrl).toArray(URL[]::new), getParent());
    }

    /**
     * A directory entry's URL must end in {@code /} or {@code URLClassLoader} treats it as a
     * jar and silently resolves nothing from it. {@code Path.toUri()} appends the slash for a
     * directory that exists — which {@link #append} has already checked — but it is asserted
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
