package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The type-name index, below completion: what it reads, and that reading it never makes the prompt wait. */
class TypeNameIndexTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("a class file's access flags are read past its constant pool - public and package-private JDK classes told apart")
    void accessFlagsAreReadFromTheBytes() throws IOException {
        var jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        byte[] list = Files.readAllBytes(jrt.getPath("modules", "java.base", "java/util/List.class"));
        byte[] immutable = Files.readAllBytes(jrt.getPath("modules", "java.base", "java/util/ImmutableCollections.class"));

        assertThat(TypeNameIndex.accessFlags(list) & 0x0001).as("java.util.List is public").isEqualTo(1);
        assertThat(TypeNameIndex.accessFlags(immutable) & 0x0001).as("ImmutableCollections is not").isZero();
    }

    @Test
    @DisplayName("the JDK offers its exported packages' public classes, and nothing from a package it does not export")
    void theJdkOffersOnlyWhatItExports() {
        TypeNameIndex index = new TypeNameIndex();

        assertThat(index.classesIn("java.util", List.of())).contains("List", "LinkedList")
                .doesNotContain("ImmutableCollections");
        assertThat(index.packagesStartingWith("jdk.internal.m", List.of())).isEmpty();
        assertThat(index.classesIn("jdk.internal.misc", List.of())).isEmpty();
    }

    @Test
    @DisplayName("tracking 150 jars does none of the indexing on the caller's thread, and a query meanwhile answers with what is ready")
    void tracking150JarsNeverMakesTheCallerWait() throws Exception {
        List<String> classpath = new ArrayList<>();
        for (int jar = 0; jar < 150; jar++) {
            classpath.add(jar(tempDir.resolve("lib" + jar + ".jar"), "com/acme/p" + jar, 200).toString());
        }
        // The indexer's thread is held at a gate, so whatever is indexed before it opens was indexed
        // by the caller - which is what must never happen. A timing threshold could not tell.
        java.util.concurrent.ExecutorService indexer = java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
        indexer.submit(() -> {
            gate.await();
            return null;
        });
        TypeNameIndex index = new TypeNameIndex(indexer);

        index.track(classpath);
        assertThat(index.classesIn("com.acme.p149", classpath)).as("nothing indexed yet, and no wait for it").isEmpty();
        assertThat(index.classesIn("java.util", classpath)).as("the JDK half needs no index").contains("List");

        gate.countDown();
        index.awaitIdle();
        assertThat(index.classesIn("com.acme.p149", classpath)).hasSize(200);
        assertThat(index.packagesStartingWith("com.acme.p", classpath)).hasSize(150);
        indexer.shutdown();
    }

    @Test
    @DisplayName("a jar rewritten after it was indexed is indexed again; an entry no longer on the classpath offers nothing")
    void theIndexFollowsTheClasspath() throws IOException {
        Path jar = jar(tempDir.resolve("lib.jar"), "com/acme/a", 1);
        TypeNameIndex index = new TypeNameIndex();
        index.track(List.of(jar.toString()));
        index.awaitIdle();
        assertThat(index.classesIn("com.acme.a", List.of(jar.toString()))).containsExactly("C0");

        jar(jar, "com/acme/a", 2);
        Files.setLastModifiedTime(jar, FileTime.fromMillis(Files.getLastModifiedTime(jar).toMillis() + 2_000));
        index.track(List.of());
        index.track(List.of(jar.toString()));
        index.awaitIdle();
        assertThat(index.classesIn("com.acme.a", List.of(jar.toString()))).containsExactly("C0", "C1");

        assertThat(index.classesIn("com.acme.a", List.of())).as("asked about a classpath without it").isEmpty();
    }

    /** A jar of {@code count} class entries in {@code packagePath}; indexing reads names, never the bytes. */
    private static Path jar(Path target, String packagePath, int count) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(target))) {
            for (int i = 0; i < count; i++) {
                out.putNextEntry(new JarEntry(packagePath + "/C" + i + ".class"));
                out.closeEntry();
            }
            out.putNextEntry(new JarEntry(packagePath + "/C0$Nested.class"));
            out.closeEntry();
        }
        return target;
    }
}
