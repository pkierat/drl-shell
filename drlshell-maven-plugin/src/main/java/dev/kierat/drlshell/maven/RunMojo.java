package dev.kierat.drlshell.maven;

import java.util.List;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

/**
 * Resolves the project's classpath for the shell. Starting the shell comes later; for now the
 * goal only reports what it would start it with.
 *
 * <p>Test-scope resolution is requested whatever {@code scope} says: Maven resolves a project's
 * dependencies once, before the goal runs, and a goal that asked only for runtime would leave
 * {@code scope=test} with an incomplete test classpath. The goal never builds the project, so it
 * does not bind to a lifecycle phase and forks no lifecycle.
 */
@Mojo(name = "run", requiresDependencyResolution = ResolutionScope.TEST)
public class RunMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /** Which of the project's classpaths the shell sees: {@code runtime} or {@code test}. */
    @Parameter(property = "drlshell.scope", defaultValue = "runtime")
    private String scope;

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
        getLog().info("Resolved " + classpath.size() + " classpath entries for scope " + scope);
        classpath.forEach(entry -> getLog().debug("  " + entry));
    }
}
