# Acceptance criteria transcribed from docs/user-stories.adoc, US-07.
#
# The story's "Extend a declared or imported type" scenario is split here into three
# independently executable scenarios (declared supertype, classpath supertype,
# unresolvable supertype), since one Gherkin scenario cannot hold three distinct "When"
# cases. Each keeps the story's own "Then" wording for the case it covers, rather than
# inventing new assertions.
#
# "RuntimeException" is used as the classpath-supertype example because java.lang types
# resolve without an explicit import (US-06's "pre-imported defaults" scenario) — so this
# exercises "resolved from ... imports" without reaching into US-06's /import command,
# which is out of scope for this feature.
Feature: Declare fact types
  As a rule author I want to declare fact types inline, so that I can prototype rules
  before any Java classes exist.

  Scenario: Declare a type
    When I enter a complete "declare ... end" block:
      """
      declare Person
          name : String
          age  : int
      end
      """
    Then the type is generated and confirmed with its field list, in declaration order
    And the type is registered in the rule base under its declared name
    And an instance of it can be constructed, with its fields set, through the generated type itself, independently of any other command

  Scenario: Declare with metadata
    When I enter a complete "declare ... end" block:
      """
      declare Order
          @role( fact )
          id    : String @key
          total : double
      end
      """
    Then the annotations are honoured by the generated type

  Scenario: Extend a declared type
    Given a type "Animal" has already been declared:
      """
      declare Animal
          name : String
      end
      """
    When I enter a complete "declare ... end" block:
      """
      declare Dog extends Animal
          breed : String
      end
      """
    Then the supertype is resolved from declared types and imports
    And an instance of the new type is also an instance of the supertype

  Scenario: Extend a type from the classpath
    When I enter a complete "declare ... end" block:
      """
      declare MyError extends RuntimeException
          code : int
      end
      """
    Then the supertype is resolved from declared types and imports
    And an instance of the new type is also an instance of the supertype

  Scenario: An unresolvable supertype is reported as an error
    When I enter a complete "declare ... end" block:
      """
      declare Dog extends Mammal
          breed : String
      end
      """
    Then an unresolvable supertype is reported as an error
    And the session is unchanged

  Scenario: Redeclaring a type is a type change, not an edit
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I declare "Person" again:
      """
      declare Person
          name  : String
          age   : int
          email : String
      end
      """
    Then the type is regenerated and registered as before
    And the confirmation names the snippet it replaced
