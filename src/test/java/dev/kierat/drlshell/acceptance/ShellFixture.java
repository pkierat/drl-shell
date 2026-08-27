package dev.kierat.drlshell.acceptance;

import java.util.ArrayList;
import java.util.List;

/**
 * State shared between step classes within one scenario.
 *
 * <p>Instantiated per scenario by cucumber-picocontainer, so step classes can declare it
 * as a constructor parameter and see the same instance.
 */
public class ShellFixture {

    private final List<String> output = new ArrayList<>();

    public void record(String line) {
        output.add(line);
    }

    public List<String> output() {
        return List.copyOf(output);
    }
}
