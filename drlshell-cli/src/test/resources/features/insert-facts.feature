# Acceptance criteria for US-16, transcribed from its story file under docs/stories/.

Feature: Insert a fact
  As a rule author I want to insert a fact by writing it the way I write a pattern, so that I
  can set up a scenario quickly.

  Scenario: Insert with named fields
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    Then the fact is constructed and inserted into working memory
    And the shell prints the assigned fact handle id and a summary of the fact
    And no rules fire yet

  Scenario: Insert from a Java expression
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert new Person("Ann", 30)
      """
    Then the expression is evaluated and the resulting object is inserted
    When I type:
      """
      /insert java.util.List.of("A1", "A2")
      """
    Then the same holds for any expression yielding an object, so that builder-built and factory-built values work without special support

  Scenario: The two notations are told apart by shape
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    Then a value written as named fields is read as an assignment list
    When I type:
      """
      /insert new Person("Bob", 12)
      """
    Then anything else in a value position is read as a Java expression
    When I type:
      """
      /insert Person("Cyd", 18)
      """
    Then a bare constructor call is an error suggesting:
      """
      new Person("Cyd", 18)
      """

  Scenario: Assignment is the notation the shell prints
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    Then the shell prints:
      """
      $1  Person(name="Ann", age=30)
      """

  Scenario: Insert several facts at once
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(name = "Ann", age = 30); Person(name = "Bob", age = 12)
      """
    Then both facts are inserted and both ids are printed

  Scenario: Insert a fully qualified class from the session classpath
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And no type has been declared in the session
    When I type "/insert new com.acme.pricing.Order()"
    Then the expression is evaluated and the resulting object is inserted as an "Order"
    And the fact is listed by /facts

  Scenario Outline: An import reaches a value
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And I type "<import>"
    When I type "/insert new Order()"
    Then the expression is evaluated and the resulting object is inserted as an "Order"
    And "/update $1 new Order()" replaces it, evaluated the same way

    Examples:
      | import                        |
      | import com.acme.pricing.Order |
      | import com.acme.pricing.*     |

  Scenario: Insert a classpath class with named fields
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And I type "import com.acme.pricing.*"
    When I type "/insert Order(total = 900)"
    Then the expression is evaluated and the resulting object is inserted as an "Order"
    And the inserted Order's total is 900
    And "/insert Order(discount = 5)" is rejected naming "Order" and "discount", and nothing more is inserted

  Scenario: A classpath class is printed in the assignment notation too
    Given "com.acme.pricing.Order" is compiled into a directory the shell cannot already see
    And I have added that directory to the session classpath
    And I type "import com.acme.pricing.*"
    When I type "/insert Order(total = 900)"
    Then the shell prints "Order(total=900)"
    And "/facts" prints "Order(total=900)"
    And "/query Order(total > 100)" prints "Order(total=900)"
    And "/insert new java.util.ArrayList()" is printed without fields

  Scenario: Reject an unknown type
    When I type "/insert Ghost(x = 1)"
    Then an error names the type
    And nothing is inserted
    And no fact handle id is consumed

  Scenario: Reject an unknown field
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(nickname = "Ann")
      """
    Then an error names the field
    And nothing is inserted
    And no fact handle id is consumed

  Scenario: Reject a value of the wrong type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type:
      """
      /insert Person(name = "Ann", age = "thirty")
      """
    Then an error names the field whose value is invalid
    And nothing is inserted
    And no fact handle id is consumed
