# Acceptance criteria transcribed from docs/user-stories.adoc, US-06, plus the both-forms claim
# that story's own NOTE makes ("the trailing ';' is optional, and both forms must be accepted").
#
# One deliberate paraphrase, for the same reason extend-classpath.feature makes it: a class the
# scenario imports must genuinely be absent from the test JVM's own classpath, or the scenario
# proves nothing about resolution. ImportSteps compiles it into a scenario-scoped temporary
# directory and adds that directory with a real "/classpath add <path>" first — US-04, which
# this story is deliberately sequenced behind.
Feature: Add imports
  As a rule author I want to import types the way I would at the top of a .drl file, so that
  I can refer to them by simple name in patterns.

  Scenario: Import a type
    Given "com.acme.pricing.Order" is on the session classpath
    When I type "import com.acme.pricing.Order"
    Then the import is confirmed
    And "Order" resolves in subsequent patterns

  Scenario: Import a static method
    When I type "import static java.lang.Math.max"
    Then "max(...)" is usable in constraints and consequences

  Scenario: Import an unresolvable type
    When I import a type that is not on the classpath
    Then an error states that the type cannot be resolved
    And suggests "/classpath add <path>"
    And no snippet is recorded

  Scenario: Java and Drools defaults are pre-imported
    Given a fresh session
    Then "java.lang.*" and the Drools built-ins are already available without an import

  Scenario: The trailing semicolon is optional
    Given "com.acme.pricing.Order" is on the session classpath
    When I type "import com.acme.pricing.Order;"
    Then the import is confirmed
    And the unterminated form is accepted exactly the same way

  Scenario: An import is an ordinary snippet
    Given "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.Order"
    When I type "/list imports"
    Then the import is listed as a snippet of kind import
    And "/rules" counts it among the imports
    And "/save" writes it in the file's import section
    And "/drop import Order" removes it
