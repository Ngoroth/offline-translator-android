package io.github.ngoroth.offlinetranslator.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MozillaConversationReplayBoundaryTest {
    @Test fun completeReplayDoesNotRequireATruncationCause() {
        assertTrue(mozillaReplayDeliveryIsValid(64_000, 64_000, 1, null))
    }

    @Test fun trailingPcmMayBeOmittedAfterTheFirstAcceptedSegmentClosesCapture() {
        assertTrue(mozillaReplayDeliveryIsValid(64_000, 51_200, 1, 1))
    }

    @Test fun partialReplayWithoutMatchingAcceptedTurnClosureFails() {
        assertFalse(mozillaReplayDeliveryIsValid(64_000, 51_200, 1, null))
        assertFalse(mozillaReplayDeliveryIsValid(64_000, 51_200, null, 1))
        assertFalse(mozillaReplayDeliveryIsValid(64_000, 51_200, 1, 2))
    }
}
