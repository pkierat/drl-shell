# Acceptance criteria for US-49, transcribed from its story file under docs/stories/.
#
# "A type I did not change keeps its facts" was first transcribed into redefine-fact-type.feature,
# when keeping facts retired the scenario it replaced there, and lives here now with the rest.

Feature: Keep facts across a redefinition
  As a rule author I want to redefine a declared type without losing the facts I have already
  set up, whenever they still fit it.

  Background:
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """

  Scenario: A redefinition that fits keeps its facts
    Given a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18)
      then
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type:
      """
      /insert Person(name = "Bob", age = 40)
      """
    And I type "/fire"
    When I declare "Person" again:
      """
      declare Person
          age  : long
          name : String
      end
      """
    Then the shell reports it kept 2 fact(s) and lists none as retracted
    And the facts are still in working memory under their ids, with their values:
      | id | fact                        |
      | 1  | Person(age=30, name="Ann")  |
      | 2  | Person(age=40, name="Bob")  |
    And "adult" fires 2 times under the new definition

  Scenario Outline: What fits
    Given I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I redeclare "Person" with the fields "<fields>"
    Then the "Person" fact is <verdict>

    Examples:
      | fields                                 | verdict   |
      | age : int, name : String               | kept      |
      | name : String, age : long              | kept      |
      | name : String, age : double            | kept      |
      | name : String, age : Integer           | kept      |
      | name : Object, age : int               | kept      |
      | name : String, age : float             | retracted |
      | name : String, age : short             | retracted |
      | name : String, age : String            | retracted |
      | name : String                          | retracted |
      | name : String, age : int, email : String | retracted |

  Scenario: A boxed field does not fit its primitive
    Given I declare "Person" again:
      """
      declare Person
          name : String
          age  : Integer
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I redeclare "Person" with the fields "name : String, age : int"
    Then the "Person" fact is retracted

  Scenario: A change of annotation or supertype is judged by the fields alone
    Given a type "Named" has already been declared:
      """
      declare Named
          name : String
      end
      """
    And a type "Member" has already been declared:
      """
      declare Member extends Named
          age : int
      end
      """
    And I type:
      """
      /insert Member(name = "Ann", age = 30)
      """
    When I declare "Member" again:
      """
      declare Member
          @role(fact)
          name : String
          age  : int
      end
      """
    Then the "Member" fact is kept

  Scenario Outline: A redefinition that does not fit costs that type's facts
    Given I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    When I redeclare "Person" with the fields "<fields>"
    Then the "Person" fact is retracted and listed as "Person(name=\"Ann\", age=30)"
    And the shell states that a type change invalidates facts of that type

    Examples:
      | change    | fields                                    |
      | adding    | name : String, age : int, email : String  |
      | removing  | name : String                             |
      | narrowing | name : String, age : short                |

  Scenario: A type I did not change keeps its facts
    Given a type "Order" has already been declared:
      """
      declare Order
          total : double
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type "/insert Order(total = 9.99)"
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then only the "Person" fact is retracted and listed
    And the "Order" fact is still in working memory, with its values and its id

  Scenario: A value of a type that does not fit does not fit either
    Given a type "PersonId" has already been declared:
      """
      declare PersonId
          value : long
      end
      """
    And a type "Badge" has already been declared:
      """
      declare Badge
          holder : String
          id     : PersonId
      end
      """
    And a type "Pass" has already been declared:
      """
      declare Pass
          holder : String
          token  : Object
      end
      """
    And I type:
      """
      /insert Badge(holder = "Ann", id = new PersonId(7))
      """
    And I type:
      """
      /insert Pass(holder = "Bob", token = new PersonId(8))
      """
    When I redeclare "PersonId" with the fields "value : int"
    Then the retracted facts are exactly those of "Badge" and "Pass"

  Scenario: A declared-type value inside a collection does not fit
    Given a type "Team" has already been declared:
      """
      declare Team
          members : java.util.List
      end
      """
    And I type:
      """
      /insert Team(members = java.util.List.of(new Person("Ann", 30)))
      """
    And I type:
      """
      /insert Person(name = "Bob", age = 40)
      """
    When I redeclare "Person" with the fields "name : String, age : long"
    Then the retracted facts are exactly those of "Team"
    And the "Person" fact is kept

  Scenario: Facts of a classpath type are untouched
    Given a classpath fact is in working memory
    When I redeclare "Person" with the fields "name : String, age : int, email : String"
    Then the classpath fact is the same object it was

  Scenario: The cost of a redefinition is reported
    Given I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And a classpath fact is in working memory
    When I redeclare "Person" with the fields "name : String, age : long"
    Then the shell reports it kept 1 fact(s) and lists none as retracted
    And the shell says 2 live fact(s) are eligible to match and fire again
    When I redeclare "Person" with the fields "name : String, age : long"
    Then the shell says 1 live fact(s) are eligible to match and fire again
    When I type "/delete --all --force"
    And I redeclare "Person" with the fields "name : String, age : int"
    Then the shell says nothing about facts being eligible to fire again

  Scenario: A rejected redefinition touches nothing
    Given a type "Order" has already been declared:
      """
      declare Order
          total : double
      end
      """
    And a rule "anything" already exists:
      """
      rule "anything"
      when
          Object()
      then
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type "/insert Order(total = 9.99)"
    And a classpath fact is in working memory
    When I declare "Person" again:
      """
      declare Person
          name : String
          age  : NoSuchType
      end
      """
    Then the redefinition is rejected and the previous Person definition remains in force
    And working memory is exactly as it was
    And "anything" fires 3 times under the previous definition
