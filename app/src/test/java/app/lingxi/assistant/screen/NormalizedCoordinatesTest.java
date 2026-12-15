package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NormalizedCoordinatesTest {
    @Test public void mapsCornersToDisplayCorners() {
        assertEquals(0, NormalizedCoordinates.toPixel(0.0, 1920));
        assertEquals(1919, NormalizedCoordinates.toPixel(999.0, 1920));
        assertEquals(0, NormalizedCoordinates.toPixel(0.0, 1200));
        assertEquals(1199, NormalizedCoordinates.toPixel(999.0, 1200));
    }

    @Test public void centerMapsToCenter() {
        assertEquals(960, NormalizedCoordinates.toPixel(499.5, 1920));
        assertEquals(600, NormalizedCoordinates.toPixel(499.5, 1200));
    }

    @Test public void mappingIsIndependentOfCompression() {
        // A button at physical pixel (1200, 900) is normalized to the same value whether the
        // model saw a 1280-wide or 640-wide image.
        double normalized = NormalizedCoordinates.toNormalized(1200, 1920);
        assertEquals(1200, NormalizedCoordinates.toPixel(normalized, 1920));
    }

    @Test public void rejectsNonFiniteAndFarValues() {
        assertFalse(NormalizedCoordinates.isValid(Double.NaN));
        assertFalse(NormalizedCoordinates.isValid(Double.POSITIVE_INFINITY));
        assertFalse(NormalizedCoordinates.isValid(-5.0));
        assertFalse(NormalizedCoordinates.isValid(1005.0));
        assertTrue(NormalizedCoordinates.isValid(0.0));
        assertTrue(NormalizedCoordinates.isValid(999.0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidDisplaySize() {
        NormalizedCoordinates.toPixel(10.0, 0);
    }
}
