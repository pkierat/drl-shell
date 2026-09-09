package dev.kierat.drlshell.jdi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import dev.kierat.drlshell.spi.EngineRefusedException;

/** {@code T-10}: the literal-only subset this machinery can construct target-side, and its limit. */
class LiteralExpressionTest {

    @Test
    void parsesAConstructorCallWithLiteralArguments() {
        LiteralExpression.Parsed parsed = LiteralExpression.parse("Person(name = \"Ann\", age = 30)");

        assertThat(parsed.typeName()).isEqualTo("Person");
        assertThat(parsed.fields()).hasSize(2);
        assertThat(parsed.fields().get(0).name()).isEqualTo("name");
        assertThat(parsed.fields().get(0).value())
                .isEqualTo(new LiteralExpression.LiteralValue.StringLiteral("Ann"));
        assertThat(parsed.fields().get(1).name()).isEqualTo("age");
        assertThat(parsed.fields().get(1).value())
                .isEqualTo(new LiteralExpression.LiteralValue.LongLiteral(30));
    }

    @Test
    void parsesEveryLiteralShape() {
        LiteralExpression.Parsed parsed = LiteralExpression.parse(
                "Order(flag = true, missing = null, price = 9.99, note = \"say \\\"hi\\\"\")");

        assertThat(parsed.fields().get(0).value()).isEqualTo(new LiteralExpression.LiteralValue.BooleanLiteral(true));
        assertThat(parsed.fields().get(1).value()).isEqualTo(new LiteralExpression.LiteralValue.NullLiteral());
        assertThat(parsed.fields().get(2).value())
                .isEqualTo(new LiteralExpression.LiteralValue.DoubleLiteral(9.99));
        assertThat(parsed.fields().get(3).value())
                .isEqualTo(new LiteralExpression.LiteralValue.StringLiteral("say \"hi\""));
    }

    @Test
    void aZeroFieldConstructorCallIsFine() {
        LiteralExpression.Parsed parsed = LiteralExpression.parse("Marker()");

        assertThat(parsed.typeName()).isEqualTo("Marker");
        assertThat(parsed.fields()).isEmpty();
    }

    @Test
    void refusesSomethingThatIsNotACallShapeAtAll() {
        assertThatThrownBy(() -> LiteralExpression.parse("not a call"))
                .isInstanceOf(EngineRefusedException.class);
    }

    @Test
    void refusesANestedConstructorArgumentNamingTheLimit() {
        assertThatThrownBy(() -> LiteralExpression.parse("Order(customer = Person(name = \"Ann\"))"))
                .isInstanceOf(EngineRefusedException.class)
                .hasMessageContaining("literal");
    }

    @Test
    void refusesAMethodCallArgument() {
        assertThatThrownBy(() -> LiteralExpression.parse("Order(total = computeTotal())"))
                .isInstanceOf(EngineRefusedException.class);
    }
}
