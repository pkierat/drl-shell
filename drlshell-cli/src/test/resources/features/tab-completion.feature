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
    And choosing "name = " leaves the line "/insert Person(name = "

  Scenario: A wildcard import completes no type name of its own, but the fields of a type it names
    Given "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.*"
    When I press Tab after typing "/insert "
    Then "*" is not offered
    When I press Tab after typing "/insert Order(to"
    Then "total = " is offered
    And choosing "total = " leaves the line "/insert Order(total = "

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
    And a file "other.dsh" exists in the completion sandbox directory
    When I press Tab after typing "/open <dir>/scen"
    Then a path ending with "scenario.dsh" is offered
    And no path ending with "other.dsh" is offered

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

  # US-37: completion while a definition is typed.

  Scenario: Complete an opening keyword at a fresh prompt
    When I press Tab after typing "de"
    Then "declare" is offered
    When I press Tab after typing ""
    Then "rule" is offered
    And "query" is offered
    And "/fire" is offered

  Scenario: Complete a rule attribute
    Given a pending rule whose name has been typed and whose "when" has not
    When I press Tab after typing ""
    Then "salience" is offered
    And "no-loop" is offered
    And "when" is offered
    When I press Tab after typing "no-l"
    Then choosing "no-loop" leaves the line "no-loop "

  Scenario: Complete inside a rule's conditions
    Given a type "Order" with a field "total" has been declared
    And a pending rule whose "when" has been typed
    When I press Tab after typing "    "
    Then "not" is offered
    And "accumulate" is offered
    And "then" is offered
    And "Order" is offered

  Scenario: Complete a type name in a pattern
    Given a type "Order" with a field "total" has been declared
    And a pending rule whose "when" has been typed
    When I press Tab after typing "    $o : Ord"
    Then "Order" is offered
    And choosing "Order" leaves the line "    $o : Order "

  Scenario: Complete a field name in a pattern
    Given a type "Order" with a field "total" has been declared
    And a pending rule whose "when" has been typed
    When I press Tab after typing "    $o : Order(to"
    Then "total" is offered
    And "total = " is not offered
    And choosing "total" leaves the line "    $o : Order(total "

  Scenario: Complete inside a rule's consequence
    Given a type "Order" with a field "total" has been declared
    And a pending rule whose "then" has been typed
    When I press Tab after typing "    "
    Then "insert" is offered
    And "modify" is offered
    And "end" is offered
    And "not" is not offered

  Scenario: Complete inside a declaration
    Given a pending "declare Line" with one field typed
    When I press Tab after typing ""
    Then "end" is offered
    When I press Tab after typing "    total : "
    Then "int" is offered
    And "Integer" is offered
    And "String" is offered
    When I press Tab after typing "    total : In"
    Then "Integer" is offered
    And "int" is not offered

  Scenario: Nothing is offered inside a literal or a comment
    Given a type "Order" with a field "total" has been declared
    And a pending rule whose "when" has been typed
    When I press Tab after typing "    $o : Order(note == \"Ord"
    Then nothing is offered
    When I press Tab after typing "    // Ord"
    Then nothing is offered
    When I press Tab after typing "    $o : // Ord"
    Then nothing is offered

  # US-38: the types the session classpath and the JDK carry.

  Scenario: Complete a package and a class after "import"
    Given a jar holding "com.acme.pricing.Order" has been added with "/classpath add"
    When I press Tab after typing "import com.acme."
    Then "com.acme.pricing" is offered
    When I press Tab after typing "import com.acme.pricing.Or"
    Then "com.acme.pricing.Order" is offered
    And choosing "com.acme.pricing.Order" leaves the line "import com.acme.pricing.Order "

  Scenario: The JDK's own types are offered too
    When I press Tab after typing "import java.util.Li"
    Then "java.util.List" is offered
    And "java.util.LinkedList" is offered
    When I press Tab after typing "import java.util.Imm"
    Then "java.util.ImmutableCollections" is not offered
    When I press Tab after typing "import jdk.internal.m"
    Then "jdk.internal.misc" is not offered

  Scenario: A type a wildcard import reaches is offered by its simple name
    Given a jar holding "com.acme.pricing.Order" has been added with "/classpath add"
    And I type "import com.acme.pricing.*"
    When I press Tab after typing "/insert Or"
    Then "Order" is offered
    When I press Tab after typing "/insert new Or"
    Then "Order" is offered
    Given a pending rule whose "when" has been typed
    When I press Tab after typing "    $o : Or"
    Then "Order" is offered

  Scenario: Completion loads no class
    Given a class "com.acme.boom.Boom" whose static initializer leaves a mark is on the session classpath
    When I press Tab after typing "import com.acme.boom.Bo"
    Then "com.acme.boom.Boom" is offered
    And "com.acme.boom.Boom" has not been loaded and its static initializer has not run

  Scenario: The offer follows the classpath
    Given a jar holding "com.acme.pricing.Order" has been added with "/classpath add"
    When I press Tab after typing "import com.acme.pricing.Or"
    Then "com.acme.pricing.Order" is offered
    When that jar is taken back with "/classpath remove"
    And I press Tab after typing "import com.acme.pricing.Or"
    Then "com.acme.pricing.Order" is not offered

