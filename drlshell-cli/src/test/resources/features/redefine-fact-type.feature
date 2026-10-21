# Acceptance criteria for US-14, transcribed from its story file under docs/stories/.
#
# "A type I did not change keeps its facts" belongs to keeping facts across a redefinition, and is
# in keep-facts-across-a-redefinition.feature. "The two builds disagree" is transcribed now that a
# trigger is known: a rule whose constraint throws over a live classpath fact fails only the live
# build, since the trial build promotes nothing. Its "a fact that does not fit is listed" half is not
# reachable this way, since the restored definitions are the ones the facts were captured under.

Feature: Redefine a fact type
  As a rule author I want to retype a declared type to correct it, so that I can iterate on
  a definition while keeping the facts I have already set up - and know exactly what happens
  to those facts when I cannot keep them.

  Scenario: Redefine a fact type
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
    And I type:
      """
      /insert Person(name = "Bob", age = 12)
      """
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then every fact of that type is retracted and listed for re-insertion
    And the shell states that a type change invalidates facts of that type
    And the session stays consistent with the new definition

  Scenario: The shell never invents a fact value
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
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then the retracted value shows only the fields I originally gave it, none defaulted

  Scenario: A broken redefinition costs nothing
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
    And a rule "adult" already exists:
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
    And I type "/insert Order(total = 9.99)"
    When I declare "Person" again:
      """
      declare Person extends NoSuchSupertype
          name : String
          age  : int
      end
      """
    Then the redefinition is rejected and the previous Person definition remains in force
    And every fact of every declared type is still in working memory
    And each is still readable through its handle and still matched by the rules
    And the error is the ordinary compilation diagnostic, with nothing said about lost facts

  Scenario: The two builds disagree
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
    And a function named "boom" already exists:
      """
      function int boom(int n) { if (n > 0) { throw new IllegalStateException("boom"); } return n; }
      """
    And a rule "throws" already exists:
      """
      rule "throws"
      when
          $r : dev.kierat.drlshell.fixtures.PersonRecord()
          eval(boom($r.age()) >= 0)
      then
      end
      """
    And I type:
      """
      /insert Person(name = "Ann", age = 30)
      """
    And I type "/insert Order(total = 9.99)"
    And I type:
      """
      /insert new dev.kierat.drlshell.fixtures.PersonRecord("Rec", 5)
      """
    When I declare "Person" again:
      """
      declare Person
          name : String
          age  : long
      end
      """
    Then the live build's rejection leaves the previous Person definition in force
    And every declared fact is put back under the id it had, and none is listed as retracted
    And the shell states plainly that it could not fully honor its usual guarantee
    And it reports it put back 2 fact(s), and that 3 live fact(s) are eligible to match and fire again

  # A simple name, once bound by an import, is bound for the life of the session: the binding
  # outlives the resource that created it, and the engine reports the clash late, against
  # whatever rule first uses the name.
  Scenario: Re-import the same type
    Given "com.acme.pricing.Order" is on the session classpath
    And I type "import com.acme.pricing.Order"
    When I import a type that is already imported
    Then the import is recorded again, superseding the earlier snippet
    And nothing about what that simple name means changes

  Scenario: Rebind a simple name to a different type
    Given "com.acme.pricing.Order" and "com.acme.billing.Order" are both on the session classpath
    And I type "import com.acme.pricing.Order"
    When I import a different type under the same simple name
    Then the shell refuses, naming both types and the earlier snippet
    And what the simple name means is unchanged
    And the shell states that a simple name can be bound only once in a session, and that a fresh session is what rebinds it
