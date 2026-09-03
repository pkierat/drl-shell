# Acceptance criteria for US-08, transcribed from its story file under docs/stories/.

Feature: Define rules
  As a rule author I want to add a rule to the live rule base, so that I can see what it
  does against the facts already in working memory.

  Scenario: Add a rule
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
          tag  : String
      end
      """
    And a "Person" fact with name "Ann" and age 30 is already in working memory
    When I enter a complete "rule ... end" block:
      """
      rule "adult"
      when
          $p : Person(age >= 18, tag == null)
      then
          modify($p) { setTag("adult") }
      end
      """
    And the engine fires all rules
    Then the rule is compiled into the KieBase and confirmed by name
    And it is evaluated against the fact already in working memory

  Scenario: Rule attributes are respected
    Given a type "Person" has already been declared:
      """
      declare Person
          name  : String
          age   : int
          order : int
      end
      """
    And I enter a complete "rule ... end" block:
      """
      rule "high salience"
          salience 10
      when
          $p : Person(age >= 18, order == 0)
      then
          modify($p) { setOrder(1) }
      end
      """
    And I enter a complete "rule ... end" block:
      """
      rule "low salience"
          salience 5
      when
          $p : Person(age >= 18, order == 0)
      then
          modify($p) { setOrder(2) }
      end
      """
    And a "Person" fact with name "Cal" and age 40 is already in working memory
    When the engine fires all rules
    Then the attribute is applied as it would be in a compiled DRL file

  Scenario: Anonymous rule
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I enter a rule with no name:
      """
      rule
      when
          $p : Person(age >= 18)
      then
      end
      """
    Then the shell assigns a name of a stable, documented shape that the user could never type by hand, and reports it

  Scenario: Redefine a rule
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
          tag  : String
      end
      """
    And a "Person" fact with name "Bo" and age 25 is already in working memory
    And a rule "adult" already exists:
      """
      rule "adult"
      when
          $p : Person(age >= 18, tag == null)
      then
          modify($p) { setTag("first version") }
      end
      """
    When I define a rule named "adult" again:
      """
      rule "adult"
      when
          $p : Person(age >= 18, tag == null)
      then
          modify($p) { setTag("second version") }
      end
      """
    Then the old rule is replaced, not duplicated
    And the shell reports that the rule was replaced
    And all facts remain in working memory
    And the declared type is unchanged
    And the next firing uses the new rule

  Scenario: Reject a rule referencing an undeclared type
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I enter a complete "rule ... end" block:
      """
      rule "bad"
      when
          $v : Vehicle(speed > 100)
      then
      end
      """
    Then an unresolvable type is reported as an error
    And the previously declared type is unaffected
