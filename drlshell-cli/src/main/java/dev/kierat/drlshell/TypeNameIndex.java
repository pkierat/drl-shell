package dev.kierat.drlshell;

import java.io.IOException;
import java.lang.module.ModuleDescriptor;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The package and class names Tab completion offers from the session classpath and the JDK
 * ({@code US-38}), read from file names and class-file headers. No class is ever loaded.
 *
 * <p>Built the way jshell builds its own ({@code SourceCodeAnalysisImpl}): nothing here is ever
 * computed on the Tab path except what is cheap there.
 *
 * <ul>
 * <li><b>The JDK is read on demand.</b> Its exported packages come from the boot layer's module
 * descriptors, and one package's classes from one {@code jrt:} directory, cached once read - a few
 * milliseconds the first time, under one after, measured. A class counts when its class file says
 * it is public: the access flags follow the constant pool, so the bytes are read and nothing is
 * defined.
 * <li><b>A classpath entry is indexed in the background,</b> by one daemon thread, when
 * {@link #track} first sees it: a jar's zip directory, or a directory's tree. 150 jars take
 * 34-81 ms, measured. A jar's index is kept while its modification time is unchanged; a directory
 * is walked again whenever the tracked classpath changes, since its own time says nothing about
 * the files under it. A query reads only the entries already indexed, so Tab never waits, and an
 * answer given before indexing finishes is simply shorter.
 * </ul>
 *
 * <p>Every query names the entries it is about - the asking session's own classpath - so an entry
 * taken back by {@code /classpath remove}, or dropped by {@code /reset}, stops being offered at
 * once, whatever is still cached for it.
 *
 * <p>Only top-level classes are offered. A nested class, {@code Outer$Inner}, is left out of both
 * halves.
 */
public final class TypeNameIndex {

    private static final Logger LOG = LoggerFactory.getLogger(TypeNameIndex.class);

    private static final TypeNameIndex SHARED = new TypeNameIndex();

    private static final int ACC_PUBLIC = 0x0001;

    /** The one index every session shares; the JDK and a jar read the same for all of them. */
    public static TypeNameIndex shared() {
        return SHARED;
    }

    private final ExecutorService indexer;

    /** Indexed classpath entries, by path. */
    private final Map<String, EntryIndex> entries = new ConcurrentHashMap<>();
    /** Entries submitted to the indexer and not yet finished. */
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private volatile List<String> lastTracked = List.of();

    /** The JDK's exported packages, each with the module that holds it. */
    private final Map<String, String> jdkPackages = exportedJdkPackages();
    /** Public top-level classes of each JDK package read so far. */
    private final Map<String, SortedSet<String>> jdkClasses = new ConcurrentHashMap<>();

    TypeNameIndex() {
        this(Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "drlshell-type-index");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /** {@code indexer} runs every indexing job; a test holds it back to prove the caller never does. */
    TypeNameIndex(ExecutorService indexer) {
        this.indexer = indexer;
    }

    /**
     * Notes the classpath a session now has, and queues indexing for whatever entry is new or
     * changed. Returns at once; cheap to call on every line and every Tab.
     */
    public void track(List<String> classpath) {
        if (classpath.equals(lastTracked)) {
            return;
        }
        lastTracked = List.copyOf(classpath);
        for (String entry : classpath) {
            if (queued.add(entry)) {
                indexer.submit(() -> {
                    try {
                        index(entry);
                    } finally {
                        queued.remove(entry);
                    }
                });
            }
        }
    }

    /** Blocks until everything queued so far has been indexed. For tests; the prompt never calls it. */
    public void awaitIdle() {
        try {
            indexer.submit(() -> { }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every package on {@code classpath} or exported by the JDK whose name starts with {@code prefix}. */
    public SortedSet<String> packagesStartingWith(String prefix, List<String> classpath) {
        SortedSet<String> found = new TreeSet<>();
        jdkPackages.keySet().stream().filter(name -> name.startsWith(prefix)).forEach(found::add);
        for (String entry : classpath) {
            EntryIndex index = entries.get(entry);
            if (index != null) {
                index.classesByPackage().keySet().stream().filter(name -> name.startsWith(prefix)).forEach(found::add);
            }
        }
        return found;
    }

    /** The simple names of the top-level classes of {@code packageName}, from {@code classpath} and the JDK. */
    public SortedSet<String> classesIn(String packageName, List<String> classpath) {
        SortedSet<String> found = new TreeSet<>(jdkClassesIn(packageName));
        for (String entry : classpath) {
            EntryIndex index = entries.get(entry);
            if (index != null) {
                found.addAll(index.classesByPackage().getOrDefault(packageName, new TreeSet<>()));
            }
        }
        return found;
    }

    // ------------------------------------------------------------------------------------ JDK

    private static Map<String, String> exportedJdkPackages() {
        Map<String, String> packages = new HashMap<>();
        for (Module module : ModuleLayer.boot().modules()) {
            for (ModuleDescriptor.Exports exports : module.getDescriptor().exports()) {
                if (!exports.isQualified()) {
                    packages.put(exports.source(), module.getName());
                }
            }
        }
        return Map.copyOf(packages);
    }

    private SortedSet<String> jdkClassesIn(String packageName) {
        String module = jdkPackages.get(packageName);
        if (module == null) {
            return new TreeSet<>();
        }
        return jdkClasses.computeIfAbsent(packageName, name -> readJdkPackage(module, name));
    }

    private static SortedSet<String> readJdkPackage(String module, String packageName) {
        SortedSet<String> classes = new TreeSet<>();
        try {
            FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
            Path directory = jrt.getPath("modules", module, packageName.replace('.', '/'));
            try (Stream<Path> files = Files.list(directory)) {
                for (Path file : files.toList()) {
                    topLevelClassName(file.getFileName().toString())
                            .filter(name -> isPublic(file))
                            .ifPresent(classes::add);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("could not list JDK package {}", packageName, e);
        }
        return classes;
    }

    private static boolean isPublic(Path classFile) {
        try {
            return (accessFlags(Files.readAllBytes(classFile)) & ACC_PUBLIC) != 0;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * A class file's {@code access_flags}, which follow its constant pool. Read from the bytes,
     * entry by entry (JVMS 4.4), so that knowing whether a class is public never defines it.
     */
    static int accessFlags(byte[] bytes) {
        int position = 8; // magic, minor_version, major_version
        int count = u2(bytes, position);
        position += 2;
        for (int index = 1; index < count; index++) {
            int tag = bytes[position] & 0xff;
            position++;
            switch (tag) {
                case 1 -> position += 2 + u2(bytes, position);                     // Utf8
                case 3, 4 -> position += 4;                                        // Integer, Float
                case 5, 6 -> {                                                     // Long, Double: two slots
                    position += 8;
                    index++;
                }
                case 7, 8, 16, 19, 20 -> position += 2;                            // Class, String, MethodType, Module, Package
                case 9, 10, 11, 12, 17, 18 -> position += 4;                       // refs, NameAndType, (Invoke)Dynamic
                case 15 -> position += 3;                                          // MethodHandle
                default -> throw new IllegalArgumentException("constant pool tag " + tag);
            }
        }
        return u2(bytes, position);
    }

    private static int u2(byte[] bytes, int position) {
        return ((bytes[position] & 0xff) << 8) | (bytes[position + 1] & 0xff);
    }

    // ------------------------------------------------------------------------------ classpath

    private void index(String entry) {
        Path path = Path.of(entry);
        try {
            if (Files.isDirectory(path)) {
                entries.put(entry, new EntryIndex(-1, indexDirectory(path)));
            } else if (Files.isRegularFile(path)) {
                long modified = Files.getLastModifiedTime(path).toMillis();
                EntryIndex known = entries.get(entry);
                if (known == null || known.modified() != modified) {
                    entries.put(entry, new EntryIndex(modified, indexJar(path)));
                }
            } else {
                entries.remove(entry);
            }
        } catch (IOException | RuntimeException e) {
            // An entry that cannot be read offers nothing; it never stops the others or the shell.
            LOG.debug("could not index classpath entry {}", entry, e);
            entries.remove(entry);
        }
    }

    private static Map<String, SortedSet<String>> indexJar(Path jar) throws IOException {
        Map<String, SortedSet<String>> classes = new HashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                String name = e.nextElement().getName();
                if (!name.startsWith("META-INF/")) {
                    record(classes, name);
                }
            }
        }
        return classes;
    }

    private static Map<String, SortedSet<String>> indexDirectory(Path directory) throws IOException {
        Map<String, SortedSet<String>> classes = new HashMap<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                record(classes, directory.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/"));
            }
        }
        return classes;
    }

    /** Files {@code com/acme/Order.class} under {@code com.acme}; anything else is ignored. */
    private static void record(Map<String, SortedSet<String>> classes, String relativeName) {
        int slash = relativeName.lastIndexOf('/');
        if (slash <= 0) {
            return; // the unnamed package cannot be imported
        }
        topLevelClassName(relativeName.substring(slash + 1)).ifPresent(simpleName ->
                classes.computeIfAbsent(relativeName.substring(0, slash).replace('/', '.'), p -> new TreeSet<>())
                        .add(simpleName));
    }

    private static Optional<String> topLevelClassName(String fileName) {
        if (!fileName.endsWith(".class") || fileName.indexOf('$') >= 0
                || fileName.equals("module-info.class") || fileName.equals("package-info.class")) {
            return Optional.empty();
        }
        return Optional.of(fileName.substring(0, fileName.length() - ".class".length()));
    }

    /** One entry's classes by package; {@code modified} is a jar's time, -1 for a directory. */
    private record EntryIndex(long modified, Map<String, SortedSet<String>> classesByPackage) {
    }
}
