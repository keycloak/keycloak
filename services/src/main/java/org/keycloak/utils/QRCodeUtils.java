package org.keycloak.utils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

public class QRCodeUtils {

    /**
     * Encode specified String as a QR code in PNG format.
     * <p>
     * Each module of the code is a whole number of pixels, and the quiet zone is exactly 4 modules wide,
     * so the code stays sharp when a page shows it at its own size or a whole multiple of it.
     * The image is therefore the largest such size that fits into the given width and height,
     * and never smaller than one pixel per module.
     *
     * @param contentToEncode content to encode
     * @param width maximum width of the resulting QR code
     * @param height maximum height of the resulting QR code
     * @return bytes with encoded QR code
     */
    public static byte[] encodeAsQRBytes(String contentToEncode, int width, int height) throws WriterException, IOException {
        QRCodeWriter qrCodeWriter = new QRCodeWriter();
        // Asked for no size, ZXing renders one pixel per module and the standard quiet zone
        BitMatrix minimal = qrCodeWriter.encode(contentToEncode, BarcodeFormat.QR_CODE, 0, 0);
        int pixelsPerModule = Math.max(1, Math.min(width / minimal.getWidth(), height / minimal.getHeight()));
        BitMatrix bitMatrix = qrCodeWriter.encode(contentToEncode, BarcodeFormat.QR_CODE,
                minimal.getWidth() * pixelsPerModule, minimal.getHeight() * pixelsPerModule);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(bitMatrix, "png", bos);
        bos.close();
        return bos.toByteArray();
    }

    /**
     * Encode specified String as a QR code in PNG format
     *
     * @param contentToEncode content to encode
     * @param width maximum width of the resulting QR code
     * @param height maximum height of the resulting QR code
     * @return Encoded QR code returned in the Base64 encoded string
     * @see #encodeAsQRBytes(String, int, int)
     */
    public static String encodeAsQRString(String contentToEncode, int width, int height) throws WriterException, IOException {
        byte[] bos = encodeAsQRBytes(contentToEncode, width, height);
        return Base64.getEncoder().encodeToString(bos);
    }

}
