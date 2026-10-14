# Acceptance criteria for US-33, transcribed from its story file under docs/stories/.

Feature: Complete names with Tab
  As a rule author I want Tab completion, so that I do not have to remember exact names or
  command spellings.

  Scenario: Complete a command
    When I press Tab after typing "/fi"
    Then "/fire" is offered
    And "/facts" is not offered

  Scenario: Complete a type name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I press Tab after typing "/insert Pers"
    Then "Person" is offered

  Scenario: Complete a field name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I press Tab after typing "/insert Person("
    Then "name = " is offered
    And "age = " is offered

  Scenario: A wildcard import completes no type name of its own, but the fields of a type it names
    Given "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.*"
    When I press Tab after typing "/insert "
    Then "*" is not offered
    When I press Tab after typing "/insert Order("
    Then "total = " is offered

  Scenario: Complete a definition name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I press Tab after typing "/rules adu"
    Then "adult" is offered

  Scenario: Complete an agenda group name
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a rule "validate" already exists:
      """
      rule "validate"
          agenda-group "validate"
      when
          $p : Person(age >= 18)
      then
      end
      """
    When I press Tab after typing "/fire --agenda-group val"
    Then "validate" is offered

  Scenario: Complete a path
    Given a file "scenario.dsh" exists in the completion sandbox directory
    When I press Tab after typing "/open <dir>/scen"
    Then a path ending with "scenario.dsh" is offered

  Scenario: Complete a classpath entry to remove
    Given the completion sandbox directory is on the session classpath
    When I press Tab after typing "/classpath remove <dir>"
    Then the sandbox directory is offered as a removable entry

  Scenario: Completion never blocks
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I press Tab after typing "/insert Pers"
    Then the completion call returns promptly
    And the session is unchanged by completion
