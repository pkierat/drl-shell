package dev.kierat.drlshell.connector;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

import dev.kierat.drlshell.spi.Connector;

/**
 * {@code --connector-path <path>[:<path>...]} ({@code Q-12}; {@code US-42}, amended
 * 2026-09-14): a child {@link URLClassLoader} over <em>every</em> entry on that path, parented
 * at this class's own loader - never {@code SessionClassLoader}, the author's own append-only
 * domain classpath ({@code C-18}), which {@code /classpath add} is not the plugin mechanism for
 * - and {@link ServiceLoader} discovery of {@link Connector} implementations over it.
 *
 * <p><b>One loader over the whole path, never one per entry.</b> A connector arrives as a jar
 * with its dependencies beside it, so an entry must be able to resolve a class from a sibling
 * entry; separate loaders would make the commonest shape of a real connector undiscoverable.
 * {@link ServiceLoader}'s own de-duplication is what keeps a provider listed on two entries from
 * being instantiated twice.
 *
 * <p><b>{@code Q-7}'s third guard: one bad provider must not take down discovery of the rest.</b>
 * {@link ServiceLoader#load} is lazy - a {@link ServiceConfigurationError} for a malformed
 * {@code META-INF/services} entry or a provider class that fails to load surfaces from the
 * <em>iterator</em>, not from {@code load} itself - so this class drives the iterator by hand,
 * catching the error per element rather than around one {@code forEach} that would abandon
 * every provider after the first bad one.
 */
public final class ConnectorDiscovery {

    private ConnectorDiscovery() {
    }

    /** What {@link #discover} answers. */
    public sealed interface Result {
        /**
         * {@code connectors} is exhaustive over what a well-formed path offered - empty is a
         * legitimate answer (a path with no registered connector at all), never itself a
         * refusal.
         */
        record Discovered(List<Connector> connectors, List<String> skipped) implements Result {}

        /** {@code path} itself does not exist, or is not readable - refused before any classloader is built. */
        record Refused(String reason) implements Result {}
    }

    /**
     * Each entry of {@code path} is a directory or a jar, exactly what {@link URLClassLoader}
     * already accepts for either shape - no unzipping, no special-casing between the two.
     *
     * <p>Every entry is checked before any classloader is built, and the refusal names the
     * entry at fault rather than the whole path: the same "fail cleanly, with nothing yet
     * constructed to dispose of" discipline {@code --drl}/{@code --classpath}/{@code -f} already
     * use. An entry that exists and registers nothing is not a refusal - an empty
     * {@link Result.Discovered} is a legitimate answer for the path as a whole.
     */
    public static Result discover(List<Path> path) {
        URL[] urls = new URL[path.size()];
        for (int i = 0; i < path.size(); i++) {
            Path entry = path.get(i);
            if (!Files.exists(entry)) {
                return new Result.Refused("no such path: " + entry);
            }
            if (!Files.isReadable(entry)) {
                return new Result.Refused("not readable: " + entry);
            }
            try {
                urls[i] = entry.toUri().toURL();
            } catch (MalformedURLException e) {
                return new Result.Refused("not a usable connector path: " + entry + " (" + e.getMessage() + ")");
            }
        }

        URLClassLoader loader = new URLClassLoader(urls, ConnectorDiscovery.class.getClassLoader());
        List<Connector> connectors = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Iterator<Connector> providers = ServiceLoader.load(Connector.class, loader).iterator();
        // hasNext() can itself throw ServiceConfigurationError - a malformed provider-configuration
        // file (not a name inside it) fails there, before next() is ever reached - so the loop
        // condition is guarded exactly like the body, rather than assumed safe.
        while (true) {
            try {
                if (!providers.hasNext()) {
                    break;
                }
                connectors.add(providers.next());
            } catch (ServiceConfigurationError e) {
                skipped.add(e.getMessage());
            }
        }
        return new Result.Discovered(List.copyOf(connectors), List.copyOf(skipped));
    }
}
