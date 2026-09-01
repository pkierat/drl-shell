# Acceptance criteria transcribed from docs/user-stories.adoc, US-16 (as amended by task T1).
#
# "Insert an imported POJO" is not transcribed here: T1 split it off to US-06/US-04, neither of
# which exists yet. Every scenario below concerns a `declare`d type, which needs no import.
#
# The story's own "Reject an unknown type or field" scenario names three triggers - an unknown
# type, an unknown field, or a value of the wrong type - under one "When". Split into three
# scenarios here, exactly as declare-fact-types.feature's own header explains for a comparable
# case: one Gherkin scenario cannot hold three distinct "When" cases. Each keeps the story's own
# "Then" wording for the case it covers, except the third: "an error names the type or field"
# would collide with the second scenario's own step wording (bound, in InsertFactsSteps, to an
# assertion naming a specific unknown field), so the third scenario's own step is worded
# distinctly rather than reusing text that would invoke the wrong assertion.
#
# Cucumber expressions treat a bare "(" outside a quoted {string} as the start of an optional
# section, so a few "Then" lines below paraphrase the story's own "Type(field = value, ...)"
# shape in prose rather than transcribing the parentheses literally; the concrete commands
# themselves, inside quotes (with embedded quotes backslash-escaped, as Cucumber's {string}
# requires), keep every parenthesis verbatim.
#
# "Invoice.builder()....build()" and "Coord.of(7, 8)", the story's own builder/factory
# examples, need an import to resolve a simple name - US-06, which does not exist yet. A
# fully-qualified JDK factory call proves the same claim ("any expression yielding an object")
# without waiting on that story.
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
    When I type "/insert Person(name = \"Ann\", age = 30)"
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
    When I type "/insert new Person(\"Ann\", 30)"
    Then the expression is evaluated and the resulting object is inserted
    When I type "/insert java.util.List.of(\"A1\", \"A2\")"
    Then the same holds for any expression yielding an object, so that builder-built and factory-built values work without special support

  Scenario: The two notations are told apart by shape
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/insert Person(name = \"Ann\", age = 30)"
    Then a value written as named fields is read as an assignment list
    When I type "/insert new Person(\"Bob\", 12)"
    Then anything else in a value position is read as a Java expression
    When I type "/insert Person(\"Cyd\", 18)"
    Then a bare "Person(\"Cyd\", 18)" is an error suggesting "new Person(\"Cyd\", 18)"

  Scenario: Assignment is the notation the shell prints
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/insert Person(name = \"Ann\", age = 30)"
    Then the shell prints "$1  Person(name=\"Ann\", age=30)"

  Scenario: Insert several facts at once
    Given a type "Person" has already been declared:
      """
      declare Person
          name : String
          age  : int
      end
      """
    When I type "/insert Person(name = \"Ann\", age = 30); Person(name = \"Bob\", age = 12)"
    Then both facts are inserted and both ids are printed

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
    When I type "/insert Person(nickname = \"Ann\")"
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
    When I type "/insert Person(name = \"Ann\", age = \"thirty\")"
    Then an error names the field whose value is invalid
    And nothing is inserted
    And no fact handle id is consumed
