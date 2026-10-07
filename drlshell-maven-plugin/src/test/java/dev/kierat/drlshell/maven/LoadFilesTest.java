package dev.kierat.drlshell.maven;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoadFilesTest {

    private static final Path BASE = Path.of("/work/project");

    @Test
    void aRelativePathIsResolvedAgainstTheProjectsBaseDirectory() {
        assertThat(LoadFiles.resolve(List.of("src/main/resources/a.drl"), BASE))
                .containsExactly("/work/project/src/main/resources/a.drl");
    }

    @Test
    void anAbsolutePathIsUsedAsItIs() {
        assertThat(LoadFiles.resolve(List.of("/elsewhere/a.drl"), BASE)).containsExactly("/elsewhere/a.drl");
    }

    @Test
    void entriesAreTrimmedAndEmptyOnesIgnored() {
        assertThat(LoadFiles.resolve(List.of("  a.drl ", "", "   ", "b.drl"), BASE))
                .containsExactly("/work/project/a.drl", "/work/project/b.drl");
    }

    @Test
    void anEntryMavenInjectedAsNullIsIgnoredToo() {
        assertThat(LoadFiles.resolve(java.util.Arrays.asList("a.drl", null, "b.drl"), BASE))
                .containsExactly("/work/project/a.drl", "/work/project/b.drl");
    }

    @Test
    void theOrderGivenIsTheOrderKeptAndNothingIsDeduplicated() {
        assertThat(LoadFiles.resolve(List.of("z.drl", "a.drl", "z.drl"), BASE))
                .containsExactly("/work/project/z.drl", "/work/project/a.drl", "/work/project/z.drl");
    }

    @Test
    void nothingGivenIsNothingLoaded() {
        assertThat(LoadFiles.resolve(null, BASE)).isEmpty();
        assertThat(LoadFiles.resolve(List.of(), BASE)).isEmpty();
    }
}
