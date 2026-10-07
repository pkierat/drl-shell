package dev.kierat.drlshell.maven;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.apache.maven.plugin.MojoExecutionException;

/**
 * The Drools version the shell this plugin carries was built with. It is written into a resource
 * at build time from the version the shell's own build uses - not read from the shell jar, whose
 * manifest reports the shell's version once shaded.
 */
final class ShellDroolsVersion {

    static final String RESOURCE = "shell-drools.properties";

    private ShellDroolsVersion() {}

    static String read() throws MojoExecutionException {
        try (InputStream in = ShellDroolsVersion.class.getResourceAsStream("/" + RESOURCE)) {
            return parse(in);
        } catch (IOException e) {
            throw new MojoExecutionException("The resource " + RESOURCE + " could not be read", e);
        }
    }

    /** @param in the resource's content, or {@code null} if it was not found */
    static String parse(InputStream in) throws MojoExecutionException, IOException {
        if (in == null) {
            throw new MojoExecutionException("The resource " + RESOURCE + " is missing from the plugin");
        }
        Properties properties = new Properties();
        properties.load(in);
        String version = properties.getProperty("drools.version");
        if (version == null || version.isBlank()) {
            throw new MojoExecutionException("The resource " + RESOURCE + " has no drools.version");
        }
        if (version.contains("${")) {
            throw new MojoExecutionException("The resource " + RESOURCE + " was never filtered: its"
                    + " drools.version is still '" + version + "'");
        }
        return version.strip();
    }
}
