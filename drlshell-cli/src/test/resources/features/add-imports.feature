# Acceptance criteria for US-06, transcribed from its story file under docs/stories/.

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

  Scenario: Import several whole packages
    When I type "import java.util.*"
    And I type "import java.io.*"
    Then both wildcard imports are confirmed
    And a type from each package resolves by its simple name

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
