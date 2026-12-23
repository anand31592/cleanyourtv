package com.gathin.tvhome;

/** The values Xiaomi's power menu saves for its timer, kept free of Android classes so it can be unit tested. */
final class SleepTimer {

    static final long MINUTE_MS = 60_000L;

    private SleepTimer() {
    }

    /** Minutes for a saved menu value. The menu saves tens of minutes: 1, 3, 6, 9 or 12. 0 means no timer. */
    static int minutesFor(int menuValue) {
        switch (menuValue) {
            case 1:
            case 3:
            case 6:
            case 9:
            case 12:
                return menuValue * 10;
            default:
                return 0;
        }
    }

    /** Minutes to show for the time left, rounded up so a fresh 10 minute timer reads 10 and the last minute 1. */
    static int minutesLeft(long remainingMs) {
        return (int) ((Math.max(0, remainingMs) + MINUTE_MS - 1) / MINUTE_MS);
    }

    /** Time left on a saved timer, or 0 if there is none, it has run out, or the TV restarted since. */
    static long remainingMs(long endElapsed, int savedBoot, long nowElapsed, int currentBoot) {
        if (endElapsed <= 0 || savedBoot != currentBoot) return 0;
        return Math.max(0, endElapsed - nowElapsed);
    }
}
