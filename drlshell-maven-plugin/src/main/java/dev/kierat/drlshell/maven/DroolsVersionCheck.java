package dev.kierat.drlshell.maven;

import java.util.List;
import java.util.Optional;

/** Decides whether a project's Drools is a different one from the shell's, and what to say if so. */
final class DroolsVersionCheck {

    private DroolsVersionCheck() {}

    /** An artifact on the classpath the shell is handed: just the coordinates the comparison reads. */
    record Candidate(String groupId, String artifactId, String version) {}

    /**
     * drools-core names the engine's version; kie-api is looked at only when there is no
     * drools-core, since a project that has the engine has both and they agree.
     */
    static Optional<String> warning(String shellVersion, List<Candidate> candidates) {
        Optional<Candidate> decisive = find(candidates, "org.drools", "drools-core")
                .or(() -> find(candidates, "org.kie", "kie-api"));
        return decisive.filter(c -> !c.version().equals(shellVersion)).map(c ->
                "The project depends on Drools " + c.version() + " (" + c.groupId() + ":" + c.artifactId()
                        + "), but the shell carries Drools " + shellVersion + ". The shell's own Drools is the"
                        + " one in effect: its classes take precedence over the project's copies of the same"
                        + " classes.");
    }

    private static Optional<Candidate> find(List<Candidate> candidates, String groupId, String artifactId) {
        return candidates.stream()
                .filter(c -> c.groupId().equals(groupId) && c.artifactId().equals(artifactId))
                .findFirst();
    }
}
