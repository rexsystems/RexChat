package me.rexsystems.rexChat.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExperienceUtilsTest {

    /** The closed formula must match adding up every level one by one. */
    @Test
    void totalMatchesSumOfLevels() {
        long sum = 0;
        for (int level = 0; level <= 200; level++) {
            assertEquals(sum, ExperienceUtils.totalPoints(level, 0f), "level " + level);
            sum += ExperienceUtils.pointsToNextLevel(level);
        }
    }

    @Test
    void knownVanillaTotals() {
        assertEquals(1395, ExperienceUtils.totalPoints(30, 0f));
        assertEquals(1395 + 56, ExperienceUtils.totalPoints(30, 0.5f));
    }
}
