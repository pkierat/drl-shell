package dev.kierat.drlshell.jdi.acceptance;

import static io.cucumber.junit.platform.engine.Constants.GLUE_PROPERTY_NAME;
import static io.cucumber.junit.platform.engine.Constants.PLUGIN_PROPERTY_NAME;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeEngines;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Runs the acceptance suites for the stories only an attached transport with a listing budget can
 * satisfy - listing one type, {@code --limit} and {@code --max-facts} - through the real shell,
 * against the fixture service. Named {@code *IT}, so failsafe runs it after packaging.
 */
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("features")
@ConfigurationParameter(key = GLUE_PROPERTY_NAME, value = "dev.kierat.drlshell.jdi.acceptance")
@ConfigurationParameter(key = PLUGIN_PROPERTY_NAME,
        value = "pretty, summary, junit:target/cucumber/report.xml")
public class RunListingAcceptanceIT {
}
