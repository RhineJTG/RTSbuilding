package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
import net.minecraft.core.Vec3i;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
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

    private static BlueprintEntry entry(String fileName) {
        var blueprint = RtsBlueprint.create(fileName, fileName, BlueprintFormat.VANILLA_NBT, Vec3i.ZERO, List.of());
        return BlueprintEntry.from(Path.of(fileName), fileName, blueprint, "");
    }

    @Test
    void cancelDuringReadInvalidatesFileCallbackEvenAfterImmediateRetry() {
        var entry = entry("tower.nbt");
        var placement = new BlueprintPlacementSession(() -> entry, (status, key, detail) -> {});
        var request = placement.submission();
        request.begin(id, "house", () -> fail(), 0);
        assertTrue(placement.clear());
        assertFalse(request.pending());
        assertFalse(request.reading(id));
        assertEquals(PREFIX + "submit_cancelled", request.feedback().messageKey());
        assertFalse(placement.clear());

        UUID retry = UUID.randomUUID();
        assertTrue(request.begin(retry, "tower", () -> queued++, 1));
        assertFalse(placement.acceptRead(id, entry, 2));
        assertTrue(placement.acceptRead(retry, entry, 2));
        assertFalse(request.begin(UUID.randomUUID(), "duplicate", () -> fail(), 2));
        request.sent(false, 3);
        request.receive(retry, QUEUED, 4);
        assertEquals(1, queued);
    }

    @Test
    void readCallbackRechecksTimeAndEntryBeforeSendingEvenBeforeTheNextTick() {
        var entry = entry("house.nbt");
        var placement = new BlueprintPlacementSession(() -> entry, (status, key, detail) -> {});
        var request = placement.submission();
        request.begin(id, "house", () -> fail(), 0);
        assertFalse(placement.acceptRead(id, entry, 30_000));
        assertFalse(request.pending());
        assertEquals(PREFIX + "send_failed", request.feedback().messageKey());

        UUID retry = UUID.randomUUID();
        request.begin(retry, "tower", () -> fail(), 30_001);
        var replaced = entry("tower.nbt");
        assertFalse(placement.acceptRead(retry, replaced, 30_002));
        assertFalse(request.pending());
        assertEquals(PREFIX + "submit_cancelled", request.feedback().messageKey());
    }

    @Test
    void changingSelectionCancelsReadsButSentRequestsStillReceiveTheirReply() {
        var placement = new BlueprintPlacementSession(() -> null, (status, key, detail) -> {});
        var request = placement.submission();
        request.begin(id, "house", () -> fail(), 0);
        placement.onSelectionChanged(entry("tower.nbt"));
        assertFalse(request.reading(id));
        assertFalse(request.pending());

        UUID sent = UUID.randomUUID();
        request.begin(sent, "tower", () -> fail("Old reply must not clear the new preview"), 1);
        request.sent(false, 2);
        assertTrue(request.waitingForServer());
        assertFalse(placement.clear());
        placement.onSelectionChanged(null);
        assertTrue(request.pending());
        assertEquals(PREFIX + "waiting_server", request.feedback().messageKey());
        assertFalse(request.begin(UUID.randomUUID(), "duplicate", () -> fail(), 3));
        request.receive(sent, QUEUED, 4);
        assertFalse(request.pending());
        assertEquals(QUEUED, request.feedback());
    }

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
    void lateLegacyReplyCannotReleaseRetryAndOverlappingRepliesNeverClearItsPreview() {
        submission.begin(id, "A", () -> fail(), 0);
        submission.sent(true, 1);
        submission.tick(30_001);
        UUID retry = UUID.randomUUID();
        submission.begin(retry, "B", () -> fail(), 30_002);
        submission.sent(true, 30_003);
        submission.receive(null, new S2CBlueprintStatusPayload(INFO, PREFIX + "preparing", ""), 30_004);
        submission.receive(null, QUEUED, 30_005);
        assertTrue(submission.pending());
        assertEquals(PREFIX + "waiting_server", submission.feedback().messageKey());
        submission.receive(null, QUEUED, 30_006);
        assertFalse(submission.pending());
        assertEquals(PREFIX + "submit_uncertain", submission.feedback().messageKey());

        submission.begin(UUID.randomUUID(), "C", () -> queued++, 30_007);
        submission.sent(true, 30_008);
        submission.receive(null, QUEUED, 30_009);
        assertEquals(1, queued);
    }

    @Test
    void changingWorldRetainsOutstandingLegacyRepliesUntilDisconnect() {
        submission.begin(id, "A", () -> fail(), 0);
        submission.sent(true, 1);
        submission.leaveWorld(false);
        assertFalse(submission.pending());
        assertNull(submission.feedback());
        submission.begin(UUID.randomUUID(), "B", () -> fail(), 2);
        submission.sent(true, 3);
        submission.receive(null, new S2CBlueprintStatusPayload(ERROR, PREFIX + "parse_failed", ""), 4);
        assertTrue(submission.pending());
        submission.leaveWorld(true);
        submission.begin(UUID.randomUUID(), "C", () -> queued++, 5);
        submission.sent(true, 6);
        submission.receive(null, QUEUED, 7);
        assertEquals(1, queued);
    }

    @Test
    void lateLegacyReplyDuringReadDoesNotConsumeRetryOrMakeItAmbiguous() {
        submission.begin(id, "A", () -> fail(), 0);
        submission.sent(true, 1);
        submission.tick(30_001);
        UUID retry = UUID.randomUUID();
        submission.begin(retry, "B", () -> queued++, 30_002);
        submission.receive(null, QUEUED, 30_003);
        assertTrue(submission.reading(retry));
        submission.sent(true, 30_004);
        submission.receive(null, QUEUED, 30_005);
        assertEquals(1, queued);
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
