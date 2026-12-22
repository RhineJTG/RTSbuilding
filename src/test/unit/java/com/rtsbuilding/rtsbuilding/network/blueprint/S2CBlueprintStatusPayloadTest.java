package com.rtsbuilding.rtsbuilding.network.blueprint;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class S2CBlueprintStatusPayloadTest {
    @Test
    void optionalSubmissionReceiptRoundTripsIdentityAndOriginalStatus() {
        var status = new S2CBlueprintStatusPayload(S2CBlueprintStatusPayload.ERROR,
                "screen.rtsbuilding.blueprints.status.parse_failed", "蓝图格式错误");
        var receipt = new S2CBlueprintSubmissionPayload(UUID.randomUUID(), status);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            S2CBlueprintSubmissionPayload.STREAM_CODEC.encode(buffer, receipt);
            assertEquals(receipt, S2CBlueprintSubmissionPayload.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void constructorBoundsUntrustedFailureDetailWithoutSplittingSurrogatePair() {
        String prefix = "x".repeat(S2CBlueprintStatusPayload.MAX_TEXT_CHARS - 1);
        String oversized = prefix + "\uD83D\uDE31" + "secret-path";

        S2CBlueprintStatusPayload payload = new S2CBlueprintStatusPayload(
                S2CBlueprintStatusPayload.ERROR, "key", oversized);

        assertEquals(S2CBlueprintStatusPayload.MAX_TEXT_CHARS - 1, payload.detail().length());
        assertFalse(Character.isHighSurrogate(payload.detail().charAt(payload.detail().length() - 1)));
    }
}
