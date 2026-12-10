package com.gathin.librettv;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.util.Arrays;

import io.nayuki.qrcodegen.QrCode;

/**
 * QR code bitmap generator backed by Nayuki's qrcodegen library.
 */
public final class QrCodeUtil {

    private static final int QUIET_ZONE_MODULES = 4;

    private QrCodeUtil() {
    }

    /**
     * Generates a sharp black-and-white QR code bitmap of {@code sizePx x sizePx} pixels
     * with a 4-module white quiet zone, or returns {@code null} on invalid input or failure.
     */
    public static Bitmap generate(String text, int sizePx) {
        if (text == null || text.isEmpty() || sizePx <= 0) {
            return null;
        }
        try {
            QrCode qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM);
            int totalModules = qr.size + QUIET_ZONE_MODULES * 2;
            int[] pixels = new int[sizePx * sizePx];
            int prevMy = Integer.MIN_VALUE;

            for (int y = 0; y < sizePx; y++) {
                int my = (int) ((long) y * totalModules / sizePx) - QUIET_ZONE_MODULES;
                int rowOffset = y * sizePx;
                if (my == prevMy) {
                    System.arraycopy(pixels, (y - 1) * sizePx, pixels, rowOffset, sizePx);
                    continue;
                }
                prevMy = my;
                if (my < 0 || my >= qr.size) {
                    Arrays.fill(pixels, rowOffset, rowOffset + sizePx, Color.WHITE);
                    continue;
                }
                for (int x = 0; x < sizePx; x++) {
                    int mx = (int) ((long) x * totalModules / sizePx) - QUIET_ZONE_MODULES;
                    boolean dark = mx >= 0 && mx < qr.size && qr.getModule(mx, my);
                    pixels[rowOffset + x] = dark ? Color.BLACK : Color.WHITE;
                }
            }

            Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx);
            return bitmap;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }
}
