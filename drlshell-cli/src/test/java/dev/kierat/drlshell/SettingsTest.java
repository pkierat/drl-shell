package dev.kierat.drlshell;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@code US-56}'s {@code T-1}: {@code ask} is the first setting whose validity is a fixed set
 * rather than a parse - the default, each of the four values round-tripping, and an unrecognised
 * value refused naming all four.
 */
class SettingsTest {

    @Test
    void askDefaultsToRemote() {
        Settings settings = new Settings();

        assertThat(settings.askPolicy()).isEqualTo("remote");
        assertThat(settings.defaultOf(Settings.ASK)).isEqualTo("remote");
    }

    @Test
    void askListsBesideTheOtherThreeSettings() {
        Settings settings = new Settings();

        assertThat(settings.names()).contains(Settings.ASK);
    }

    @Test
    void eachOfTheFourValuesRoundTrips() {
        Settings settings = new Settings();

        for (String value : Settings.ASK_VALUES) {
            assertThat(settings.set(Settings.ASK, value)).isEmpty();
            assertThat(settings.askPolicy()).isEqualTo(value);
        }
    }

    @Test
    void aValueIsAcceptedCaseInsensitively() {
        Settings settings = new Settings();

        assertThat(settings.set(Settings.ASK, "ALL")).isEmpty();
        assertThat(settings.askPolicy()).isEqualTo("all");
    }

    @Test
    void anUnrecognisedValueIsRefusedNamingAllFour() {
        Settings settings = new Settings();

        assertThat(settings.set(Settings.ASK, "nonsense")).isPresent().get().asString()
                .contains("none").contains("local").contains("remote").contains("all");
        // Refused, so the setting keeps its previous value.
        assertThat(settings.askPolicy()).isEqualTo("remote");
    }

    /** {@code M24 T-3}: wait defaults to unset - {@code Waits} reads a blank as "no standing override". */
    @Test
    void waitDefaultsToUnset() {
        Settings settings = new Settings();

        assertThat(settings.waitSetting()).isEmpty();
        assertThat(settings.defaultOf(Settings.WAIT)).isEmpty();
    }

    @Test
    void waitListsBesideTheOtherSettings() {
        Settings settings = new Settings();

        assertThat(settings.names()).contains(Settings.WAIT);
    }

    @Test
    void waitAcceptsADurationOrForever() {
        Settings settings = new Settings();

        assertThat(settings.set(Settings.WAIT, "30s")).isEmpty();
        assertThat(settings.waitSetting()).isEqualTo("30s");

        assertThat(settings.set(Settings.WAIT, "FOREVER")).isEmpty();
        assertThat(settings.waitSetting()).isEqualTo("forever");
    }

    @Test
    void anUnparsableWaitValueIsRefused() {
        Settings settings = new Settings();

        assertThat(settings.set(Settings.WAIT, "nonsense")).isPresent().get().asString()
                .contains("duration").contains("forever");
        assertThat(settings.waitSetting()).isEmpty();
    }
}
