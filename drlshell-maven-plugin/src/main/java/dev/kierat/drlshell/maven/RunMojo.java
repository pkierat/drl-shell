package dev.kierat.drlshell.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

/**
 * Starts the shell on the project's own classpath and waits for it to end; its exit status is the
 * build's. The shell is the jar this plugin carries, run in a child JVM of its own with the
 * terminal inherited, so it behaves exactly as it does when started by hand.
 *
 * <p>Test-scope resolution is requested whatever {@code scope} says: Maven resolves a project's
 * dependencies once, before the goal runs, and a goal that asked only for runtime would leave
 * {@code scope=test} with an incomplete test classpath. The goal never builds the project, so it
 * does not bind to a lifecycle phase and forks no lifecycle: a project that has sources but has
 * not been compiled is refused, naming the command that compiles it, and an output directory the
 * project has no sources to produce is left out of the classpath with a note saying so.
 */
@Mojo(name = "run", requiresDependencyResolution = ResolutionScope.TEST)
public class RunMojo extends AbstractMojo {

    private static final String SHELL_GROUP = "dev.kierat";
    private static final String SHELL_ARTIFACT = "drlshell-dist";

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /** The plugin's own resolved artifacts: where the shell's jar is found. */
    @Parameter(defaultValue = "${plugin.artifacts}", readonly = true, required = true)
    private List<Artifact> pluginArtifacts;

    /** Which of the project's classpaths the shell sees: {@code runtime} or {@code test}. */
    @Parameter(property = "drlshell.scope", defaultValue = "runtime")
    private String scope;

    /**
     * DRL files the shell loads once the classpath is in place, in the order given, so a later file
     * may use what an earlier one declares. Comma-separated on the command line
     * ({@code -Ddrlshell.load=a.drl,b.drl}), or a list in the plugin's configuration. A relative
     * path is relative to the project's base directory. A file that cannot be opened or does not
     * compile stops the shell before it shows a prompt, and so fails the build.
     */
    @Parameter(property = "drlshell.load")
    private List<String> load;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        List<String> classpath;
        try {
            classpath = ClasspathSelection.select(
                    scope, project.getRuntimeClasspathElements(), project.getTestClasspathElements());
        } catch (IllegalArgumentException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("The project's classpath could not be resolved", e);
        }
        ClasspathCheck.Outcome checked = ClasspathCheck.check(scope, classpath,
                project.getBuild().getOutputDirectory(), project.getBuild().getTestOutputDirectory(),
                hasFiles(project.getCompileSourceRoots()), hasFiles(project.getTestCompileSourceRoots()),
                path -> Files.exists(Path.of(path)));
        if (checked.refusal() != null) {
            throw new MojoFailureException(checked.refusal());
        }
        checked.leftOut().forEach(entry ->
                getLog().info(entry + " does not exist, so it was left out of the classpath"));
        classpath = checked.entries();
        getLog().debug("Resolved " + classpath.size() + " classpath entries for scope " + scope);
        classpath.forEach(entry -> getLog().debug("  " + entry));

        DroolsVersionCheck.warning(ShellDroolsVersion.read(), candidatesOn(classpath))
                .ifPresent(getLog()::warn);

        List<String> command = ShellCommandLine.build(
                File.pathSeparator, javaExecutable(), shellJar().getAbsolutePath(), classpath,
                LoadFiles.resolve(load, project.getBasedir().toPath()));
        getLog().debug("Starting " + command);

        if (System.console() == null) {
            getLog().info("No terminal was found: the shell will read standard input as a script"
                    + " and exit when it ends.");
        }

        int status = runAndWait(command);
        if (status != 0) {
            throw new MojoFailureException("The shell exited with status " + status);
        }
    }

    /**
     * The project's resolved artifacts that are actually on the classpath being handed over. Test
     * scope is always resolved (see the class comment), so the artifact set is wider than the
     * classpath for {@code scope=runtime}; an artifact counts only when its file is one of the final
     * classpath entries.
     */
    private List<DroolsVersionCheck.Candidate> candidatesOn(List<String> classpath) {
        Set<Path> entries = classpath.stream()
                .map(entry -> Path.of(entry).toAbsolutePath().normalize())
                .collect(Collectors.toSet());
        return project.getArtifacts().stream()
                .filter(a -> a.getFile() != null && entries.contains(a.getFile().toPath().toAbsolutePath().normalize()))
                .map(a -> new DroolsVersionCheck.Candidate(a.getGroupId(), a.getArtifactId(), a.getVersion()))
                .toList();
    }

    /** Whether any of the source roots exists and holds a file: an empty tree is not a project's sources. */
    private static boolean hasFiles(List<String> sourceRoots) throws MojoExecutionException {
        for (String root : sourceRoots) {
            Path path = Path.of(root);
            if (Files.isDirectory(path)) {
                try (Stream<Path> files = Files.walk(path)) {
                    if (files.anyMatch(Files::isRegularFile)) {
                        return true;
                    }
                } catch (IOException e) {
                    throw new MojoExecutionException("The source directory " + root + " could not be read", e);
                }
            }
        }
        return false;
    }

    private File shellJar() throws MojoExecutionException {
        return pluginArtifacts.stream()
                .filter(a -> SHELL_GROUP.equals(a.getGroupId()) && SHELL_ARTIFACT.equals(a.getArtifactId()))
                .map(Artifact::getFile)
                .filter(f -> f != null)
                .findFirst()
                .orElseThrow(() -> new MojoExecutionException(
                        "The shell's jar (" + SHELL_GROUP + ":" + SHELL_ARTIFACT
                                + ") is not among this plugin's own artifacts"));
    }

    /** The JVM Maven itself runs on, so the shell sees the same Java the build does. */
    private static String javaExecutable() {
        return new File(new File(System.getProperty("java.home"), "bin"), "java").getPath();
    }

    private int runAndWait(List<String> command) throws MojoExecutionException {
        Process process;
        try {
            process = new ProcessBuilder(command).directory(project.getBasedir()).inheritIO().start();
        } catch (IOException e) {
            throw new MojoExecutionException("The shell could not be started", e);
        }
        // Without this, a Maven that is terminated (SIGTERM) leaves the shell running with nothing
        // left to end it: a child JVM does not die with its parent.
        Thread killShell = new Thread(process::destroy, "drlshell-destroy");
        Runtime.getRuntime().addShutdownHook(killShell);
        InterruptIgnoring.WhileRunning ignoring = InterruptIgnoring.install(getLog());
        try {
            return process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroy();
            throw new MojoExecutionException("Interrupted while waiting for the shell", e);
        } finally {
            ignoring.restore();
            try {
                Runtime.getRuntime().removeShutdownHook(killShell);
            } catch (IllegalStateException alreadyShuttingDown) {
                // the hook is the one running; nothing to remove
            }
        }
    }
}
