package org.keycloak.utils;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A QR code is a grid of square modules, surrounded by a quiet zone of 4 light modules.
 * It stays sharp only when each module is a whole number of pixels: otherwise the edges between modules
 * blur into grey, which makes the code harder to scan from a screen.
 * When the requested size is not a multiple of the grid, ZXing adds the leftover pixels to the quiet zone,
 * so the code looks smaller and is surrounded by a wide margin.
 */
public class QRCodeUtilsTest {

    private static final int QUIET_ZONE_MODULES = 4;
    private static final int FINDER_PATTERN_MODULES = 7;

    /**
     * Longer content needs a larger grid, which leaves fewer whole pixels per module in 246 px:
     * 10 characters give 21 modules (8 px each), 100 give 37 (5 px), 300 give 61 (3 px) and 600 give 85 (2 px).
     * The image may therefore be smaller than requested, but never larger.
     */
    @ParameterizedTest
    @ValueSource(ints = {10, 100, 300, 600})
    public void moduleIsWholePixelsAndQuietZoneIsFourModules(int contentLength) throws Exception {
        String content = "x".repeat(contentLength);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(QRCodeUtils.encodeAsQRBytes(content, 246, 246)));

        assertEquals(image.getWidth(), image.getHeight());
        assertTrue(image.getWidth() <= 246, "larger than requested: " + image.getWidth());

        // Measure the module size from the top-left finder pattern: its top edge is a dark line of 7 modules,
        // and it starts right after the quiet zone.
        int quietZone = firstDarkPixel(image);
        int finder = 0;
        while (isDark(image, quietZone + finder, quietZone)) {
            finder++;
        }
        assertEquals(0, finder % FINDER_PATTERN_MODULES, "finder pattern of " + finder + " px is not a whole number of modules");
        int pixelsPerModule = finder / FINDER_PATTERN_MODULES;

        // Without the fix, the quiet zone would also hold the leftover pixels.
        assertEquals(QUIET_ZONE_MODULES * pixelsPerModule, quietZone, "quiet zone in px");
        assertEquals(0, image.getWidth() % pixelsPerModule, "image width is not a whole number of modules");

        // The image is still a valid QR code with the original content.

        String decoded = new MultiFormatReader().decode(
                new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)))).getText();
        assertEquals(content, decoded);
    }

    // The top-left corner of the finder pattern is the first dark pixel on the diagonal.
    private static int firstDarkPixel(BufferedImage image) {
        int i = 0;
        while (!isDark(image, i, i)) {
            i++;
        }
        return i;
    }

    // The image is black and white, so the lowest byte (blue) is enough to tell dark from light.
    private static boolean isDark(BufferedImage image, int x, int y) {
        return (image.getRGB(x, y) & 0xFF) < 128;
    }
}
