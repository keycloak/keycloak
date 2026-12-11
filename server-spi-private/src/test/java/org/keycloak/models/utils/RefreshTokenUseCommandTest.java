package org.keycloak.models.utils;

import java.util.HashMap;
import java.util.Map;

import org.keycloak.models.RefreshTokenReuseException;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class RefreshTokenUseCommandTest {

    private static final String USE_COUNT = RefreshTokenUseCommand.USE_PREFIX + "family";

    @Test
    public void strictRotationAllowsOneUse() {
        Map<String, String> notes = new HashMap<>();
        RefreshTokenUseCommand first = command("old", "new", 0, "first");
        first.validate(notes);
        first.apply(notes);

        assertEquals("1", notes.get(USE_COUNT));
        assertThrows(RefreshTokenReuseException.class, () -> command("old", "newer", 0, "second").apply(notes));
    }

    @Test
    public void maxReuseAllowsNAdditionalUses() {
        Map<String, String> notes = new HashMap<>();
        for (int attempt = 0; attempt < 3; attempt++) {
            command("old", "new-" + attempt, 2, "attempt-" + attempt).apply(notes);
        }

        assertEquals("3", notes.get(USE_COUNT));
        assertThrows(RefreshTokenReuseException.class, () -> command("old", "fourth", 2, "fourth").apply(notes));
    }

    @Test
    public void retryOfLatestAttemptDoesNotConsumeAnotherUse() {
        Map<String, String> notes = new HashMap<>();
        RefreshTokenUseCommand command = command("old", "new", 0, "attempt");
        command.apply(notes);
        command.apply(notes);

        assertEquals("1", notes.get(USE_COUNT));
    }

    @Test
    public void storeRejectsAfterPreliminaryCheckOnStaleView() {
        Map<String, String> localView = new HashMap<>();
        Map<String, String> authoritativeStore = new HashMap<>();
        RefreshTokenUseCommand first = command("old", "new", 0, "first");
        RefreshTokenUseCommand concurrent = command("old", "other", 0, "concurrent");

        first.validate(localView);
        concurrent.apply(authoritativeStore);

        assertThrows(RefreshTokenReuseException.class, () -> first.apply(authoritativeStore));
        assertEquals("1", authoritativeStore.get(USE_COUNT));
    }

    @Test
    public void newerTokenResetsCountAndStaleTokenIsRejected() {
        Map<String, String> notes = new HashMap<>();
        command("old", "new", 2, "first").apply(notes);
        command("new", "newer", 2, "second").apply(notes);

        assertEquals("1", notes.get(USE_COUNT));
        assertThrows(RefreshTokenReuseException.class, () -> command("old", "again", 2, "third").apply(notes));
    }

    private static RefreshTokenUseCommand command(String presented, String issued, int maxReuse, String attemptId) {
        return new RefreshTokenUseCommand("family", presented, 100, issued, 100, maxReuse, attemptId);
    }
}
