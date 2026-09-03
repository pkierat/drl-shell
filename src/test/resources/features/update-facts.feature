# Acceptance criteria for US-17, transcribed from its story file under docs/stories/.

Feature: Update a fact
  As a rule author I want to replace a fact already in working memory, so that I can watch
  how the rules react to the change - including when the fact's type is immutable.

  Scenario: Update by fact handle id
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
    When I type:
      """
      /update $1 Person(name = "Ann", age = 31)
      """
    Then the object behind handle $1 is replaced and the engine is notified
    And the shell prints:
      """
      $1  Person(name="Ann", age=31)
      """

  Scenario: Update an immutable fact
    Given I type:
      """
      /insert new dev.kierat.drlshell.fixtures.PersonRecord("Ann", 30)
      """
    When I type:
      """
      /update $1 new dev.kierat.drlshell.fixtures.PersonRecord("Ann", 31)
      """
    Then the replacement succeeds exactly as it does for a mutable type

  Scenario: A field I forget to restate is visible in the echo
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
    When I type "/update $1 Person(age = 31)"
    Then the echo shows the dropped field as null

  Scenario: An update that changes nothing is a no-op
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
    When I type:
      """
      /update $1 Person(name = "Ann", age = 30)
      """
    Then the shell reports a no-op
    And the engine is not notified

  Scenario: Refuse to change a fact's type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    And a type "Order" has already been declared:
      """
      declare Order
          total : double
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I type "/update $1 Order(total = 9.99)"
    Then an error states that an update may not change a fact's type
    And suggests /delete followed by /insert
    And nothing changes

  Scenario: Reject an unknown handle
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /update $99 Person(name = "Ann", age = 30)
      """
    Then an error states that the handle is unknown or has been retracted
    And nothing changes

  Scenario: Reject a handle whose fact a rule's consequence retracted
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
    And a rule "reap" already exists:
      """
      rule "reap"
      when
          $p : Person(age > 18)
      then
          delete($p);
      end
      """
    And I type "/fire"
    When I type:
      """
      /update $1 Person(name = "Zed", age = 5)
      """
    Then an error states that handle "$1" is unknown or has been retracted
    And nothing changes

  Scenario: Reject a value that cannot be constructed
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
    When I type:
      """
      /update $1 Person(nickname = "Ann")
      """
    Then a located error is reported
    And the existing fact is left untouched
