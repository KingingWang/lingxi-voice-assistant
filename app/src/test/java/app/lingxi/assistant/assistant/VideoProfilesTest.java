package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class VideoProfilesTest {
    @Test public void onlyDeviceReviewedVersionCanEnableContinuousActions() {
        assertTrue(VideoProfiles.matchesVersion("6.2.14", 200));
        assertFalse(VideoProfiles.matchesVersion("6.2.15", 200));
        assertFalse(VideoProfiles.matchesVersion("6.2.14", 201));
        assertFalse(VideoProfiles.matchesVersion(null, 200));
        assertNull("no package/version evidence means no adapter", VideoProfiles.production());
        assertTrue(new HuaweiMovieVideoProfile().allowsDeterministicOuterLoop());
        assertFalse(new FakeVideoProfile().allowsDeterministicOuterLoop());
    }
}
