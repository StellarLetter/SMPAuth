package me.stellarletter.smpauth.auth;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LoginAttemptTrackerTest {

    @Test
    void locksAfterFiveFailuresAndResetsOnSuccess() {
        LoginAttemptTracker tracker = new LoginAttemptTracker();
        UUID uuid = UUID.randomUUID();
        for (int i = 0; i < LoginAttemptTracker.MAX_FAILURES - 1; i++) {
            tracker.recordFailure(uuid);
            assertFalse(tracker.isLocked(uuid));
        }
        tracker.recordFailure(uuid);
        assertTrue(tracker.isLocked(uuid));
        assertTrue(tracker.lockedSeconds(uuid) > 0);

        tracker.reset(uuid);
        assertFalse(tracker.isLocked(uuid));
        tracker.recordFailure(uuid);
        assertFalse(tracker.isLocked(uuid));
    }

    @Test
    void failuresAreTrackedPerUuid() {
        LoginAttemptTracker tracker = new LoginAttemptTracker();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        for (int i = 0; i < LoginAttemptTracker.MAX_FAILURES; i++) {
            tracker.recordFailure(a);
        }
        assertTrue(tracker.isLocked(a));
        assertFalse(tracker.isLocked(b));
    }
}