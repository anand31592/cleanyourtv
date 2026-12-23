package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SleepTimerTest {

    @Test
    public void menuValuesMapToTheMinutesShown() {
        // Both rows are read from the TV's own SystemUI (GlobalActionsDialog.getTimerAction).
        int[] saved = {0, 1, 3, 6, 9, 12};
        int[] minutes = {0, 10, 30, 60, 90, 120};
        for (int i = 0; i < saved.length; i++) assertEquals(minutes[i], SleepTimer.minutesFor(saved[i]));
    }

    @Test
    public void unknownValuesNeverStartATimer() {
        assertEquals(0, SleepTimer.minutesFor(-1));
        assertEquals(0, SleepTimer.minutesFor(2));
        assertEquals(0, SleepTimer.minutesFor(13));
    }

    @Test
    public void countdownRoundsUpToWholeMinutes() {
        assertEquals(10, SleepTimer.minutesLeft(600_000));
        assertEquals(10, SleepTimer.minutesLeft(540_001));
        assertEquals(9, SleepTimer.minutesLeft(540_000));
        assertEquals(1, SleepTimer.minutesLeft(1));
        assertEquals(0, SleepTimer.minutesLeft(0));
        assertEquals(0, SleepTimer.minutesLeft(-5));
    }

    @Test
    public void savedTimerResumesOnlyInTheSameBoot() {
        assertEquals(4000, SleepTimer.remainingMs(10_000, 7, 6_000, 7));
        assertEquals(0, SleepTimer.remainingMs(10_000, 7, 6_000, 8));
        assertEquals(0, SleepTimer.remainingMs(10_000, 7, 12_000, 7));
        assertEquals(0, SleepTimer.remainingMs(0, 7, 6_000, 7));
    }
}
