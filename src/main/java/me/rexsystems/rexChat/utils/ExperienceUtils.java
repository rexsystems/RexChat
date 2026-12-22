package me.rexsystems.rexChat.utils;

import org.bukkit.entity.Player;

/**
 * Vanilla experience maths. {@code Player#getTotalExperience()} isn't lowered
 * when levels are spent, so the total is worked out from level + progress.
 */
public final class ExperienceUtils {

    private ExperienceUtils() {
    }

    /** Points needed to go from {@code level} to the next one. */
    public static int pointsToNextLevel(int level) {
        if (level >= 31) {
            return 9 * level - 158;
        }
        if (level >= 16) {
            return 5 * level - 38;
        }
        return 2 * level + 7;
    }

    /** Total points held at {@code level} with {@code progress} (0-1) of the bar filled. */
    public static long totalPoints(int level, float progress) {
        double base;
        if (level >= 32) {
            base = 4.5 * level * level - 162.5 * level + 2220;
        } else if (level >= 17) {
            base = 2.5 * level * level - 40.5 * level + 360;
        } else {
            base = (double) level * level + 6.0 * level;
        }
        return Math.round(base) + Math.round(progress * pointsToNextLevel(level));
    }

    /** Fill {level}, {progress}, {total}, {needed} and {player} in a template. */
    public static String fill(String template, Player player) {
        int level = player.getLevel();
        float progress = Math.max(0f, Math.min(1f, player.getExp()));
        int toNext = pointsToNextLevel(level);
        return template
                .replace("{level}", String.valueOf(level))
                .replace("{progress}", String.valueOf((int) (progress * 100)))
                .replace("{total}", String.valueOf(totalPoints(level, progress)))
                .replace("{needed}", String.valueOf(toNext - Math.round(progress * toNext)))
                .replace("{player}", player.getName());
    }
}
