package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload.*;
import static org.junit.jupiter.api.Assertions.*;

class BlueprintBuildSubmissionTest {
    private static final String PREFIX = "screen.rtsbuilding.blueprints.status.";
    private static final S2CBlueprintStatusPayload QUEUED =
            new S2CBlueprintStatusPayload(INFO, PREFIX + "queued", "42");
    private final UUID id = UUID.randomUUID();
    private int queued;
    private final BlueprintBuildSubmission submission =
            new BlueprintBuildSubmission((status, key, detail) -> {});

    @Test
    void clickImmediatelyShowsUploadAndOnlyMatchingAdmissionReleasesPreviewOnce() {
        assertTrue(submission.begin(id, "house", () -> queued++, 0));
        assertTrue(submission.reading(id));
        assertEquals(PREFIX + "uploading", submission.feedback().messageKey());
        assertFalse(submission.begin(UUID.randomUUID(), "other", () -> fail(), 1));
        submission.sent(false, 2);
        assertFalse(submission.reading(id));
        assertFalse(submission.begin(UUID.randomUUID(), "other", () -> fail(), 3));
        submission.receive(UUID.randomUUID(), QUEUED, 4);
        submission.receive(null, QUEUED, 5);
        submission.receive(null, new S2CBlueprintStatusPayload(SUCCESS, PREFIX + "complete", "7"), 6);
        assertTrue(submission.pending());
        assertEquals(PREFIX + "waiting_server", submission.feedback().messageKey());
        assertEquals(0, queued);
        submission.receive(id, QUEUED, 7);
        submission.receive(id, QUEUED, 8);
        assertFalse(submission.pending());
        assertEquals(1, queued);
        assertEquals(QUEUED, submission.feedback());
        submission.tick(6_008);
        assertNull(submission.feedback());
    }

    @Test
    void rejectionAndTimeoutKeepPreviewAndLateReplyCannotUnlockRetry() {
        submission.begin(id, "house", () -> fail(), 0);
        submission.sent(false, 50);
        submission.tick(30_049);
        assertTrue(submission.pending());
        submission.tick(30_050);
        assertFalse(submission.pending());
        assertEquals(PREFIX + "submit_timeout", submission.feedback().messageKey());
        UUID retry = UUID.randomUUID();
        assertTrue(submission.begin(retry, "house", () -> fail(), 30_100));
        submission.sent(false, 30_101);
        submission.receive(id, QUEUED, 30_102);
        assertTrue(submission.pending());
        var rejection = new S2CBlueprintStatusPayload(ERROR, PREFIX + "parse_failed", "bad data");
        submission.receive(retry, rejection, 30_103);
        assertFalse(submission.pending());
        assertEquals(rejection, submission.feedback());
    }

    @Test
    void legacyServerProgressAndPersistenceFailuresDoNotConsumeAnAdmissionReply() {
        submission.begin(id, "house", () -> queued++, 0);
        submission.sent(true, 1);
        submission.receive(null, new S2CBlueprintStatusPayload(INFO, PREFIX + "preparing", "4/10"), 2);
        submission.receive(null, new S2CBlueprintStatusPayload(ERROR, PREFIX + "admission_failed", ""), 3);
        assertTrue(submission.pending());
        submission.receive(null, QUEUED, 4);
        assertFalse(submission.pending());
        assertEquals(1, queued);
        var progress = new S2CBlueprintStatusPayload(INFO, PREFIX + "preparing", "5/10");
        submission.receive(null, progress, 5);
        assertEquals(progress, submission.feedback());
    }

    @Test
    void worldChangeAndReadFailureInvalidateOutstandingFileCallbacks() {
        submission.begin(id, "house", () -> fail(), 0);
        submission.reset();
        assertFalse(submission.reading(id));
        assertNull(submission.feedback());
        UUID retry = UUID.randomUUID();
        submission.begin(retry, "house", () -> fail(), 1);
        submission.fail(PREFIX + "read_failed", "missing", 2);
        assertFalse(submission.pending());
        assertFalse(submission.reading(retry));
        assertEquals("missing", submission.feedback().detail());
    }
}
