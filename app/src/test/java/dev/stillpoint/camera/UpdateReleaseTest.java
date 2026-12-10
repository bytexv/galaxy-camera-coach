package dev.stillpoint.camera;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

/** Runs without Android APIs or a network connection. */
public final class UpdateReleaseTest {
    private static final long DAY = 24L * 60L * 60L * 1000L;

    private static String digits(int count, char digit) {
        char[] text = new char[count];
        Arrays.fill(text, digit);
        return new String(text);
    }

    private static void newer(String high, String low) {
        assertTrue(high + " should follow " + low, UpdateRelease.compare(high, low) > 0);
        assertTrue(low + " should precede " + high, UpdateRelease.compare(low, high) < 0);
    }

    @Test public void numericOrderingConsidersMajorMinorAndPatch() {
        assertEquals(0, UpdateRelease.compare("0.0.0", "0.0.0"));
        assertEquals(0, UpdateRelease.compare("35.123.12", "35.123.12"));
        newer("10.0.0", "9.999.999");
        newer("2.10.0", "2.9.999");
        newer("1.0.10", "1.0.9");
    }

    @Test public void comparisonAvoidsOverflowEvenAtMaximumLength() {
        newer("9223372036854775808.0.0", "9223372036854775807.999.999");
        newer("2.4294967296.0", "2.4294967295.9999");
        newer("1.10.184467440737095516160", "1.10.184467440737095516159");
        String longest = digits(96, '9') + ".0.0";
        assertEquals(100, longest.length());
        assertEquals(0, UpdateRelease.compare(longest, longest));
        newer(longest, "1" + digits(95, '0') + ".0.0");
    }

    @Test public void bothArgumentsRequireCanonicalStableVersions() {
        for (String bad : new String[]{null, "", "1", "1.0", "1.0.0.0", ".0.0", "1..0",
                "01.0.0", "1.01.0", "1.0.00", "+1.0.0", "1.0.-1", "v1.0.0",
                "1.0.0-rc.1", "1.0.0+build1", "1.0.0 ", " 1.0.0", "1.0.0\n",
                "１.０.０", "1.0.0suffix", digits(97, '9') + ".0.0"}) {
            assertThrows("first argument: " + bad, IllegalArgumentException.class,
                    () -> UpdateRelease.compare(bad, "1.0.0"));
            assertThrows("second argument: " + bad, IllegalArgumentException.class,
                    () -> UpdateRelease.compare("1.0.0", bad));
        }
    }

    @Test public void automaticCheckWaitsForAFullDayAndAcceptsFirstRun() {
        long last = 5 * DAY;
        assertTrue(UpdateRelease.due(last, 0));
        assertFalse(UpdateRelease.due(last, last));
        assertFalse(UpdateRelease.due(last + DAY - 1, last));
        assertTrue(UpdateRelease.due(last + DAY, last));
        assertTrue(UpdateRelease.due(last + 5 * DAY, last));
    }

    @Test public void futureTimestampsDoNotTriggerAnotherRequest() {
        long now = 8 * DAY;
        assertFalse(UpdateRelease.due(now, now + 1));
        assertFalse(UpdateRelease.due(now, now + DAY));
        assertFalse(UpdateRelease.due(now, Long.MAX_VALUE));
    }
}
