package com.laptopchecker.service;

import java.nio.charset.StandardCharsets;

public final class EdidParser {
    private EdidParser() {
    }

    public record ParsedEdid(
            String manufacturerCode,
            int productCode,
            int manufactureWeek,
            int manufactureYear,
            int physicalWidthCm,
            int physicalHeightCm,
            double diagonalInches,
            int preferredWidthPx,
            int preferredHeightPx,
            String monitorName
    ) {
    }

    public static ParsedEdid parse(byte[] edid) {
        if (edid == null || edid.length < 128) {
            return null;
        }
        int mfgRaw = ((edid[8] & 0xFF) << 8) | (edid[9] & 0xFF);
        char c1 = (char) (((mfgRaw >> 10) & 0x1F) + 'A' - 1);
        char c2 = (char) (((mfgRaw >> 5) & 0x1F) + 'A' - 1);
        char c3 = (char) ((mfgRaw & 0x1F) + 'A' - 1);
        String manufacturer = isUpperAscii(c1) && isUpperAscii(c2) && isUpperAscii(c3)
                ? "" + c1 + c2 + c3
                : "UNK";

        int productCode = (edid[10] & 0xFF) | ((edid[11] & 0xFF) << 8);
        int week = edid[16] & 0xFF;
        int year = 1990 + (edid[17] & 0xFF);
        int widthCm = edid[21] & 0xFF;
        int heightCm = edid[22] & 0xFF;
        double diagInches = (widthCm > 0 && heightCm > 0)
                ? Math.hypot(widthCm, heightCm) / 2.54
                : 0.0;

        int prefW = 0;
        int prefH = 0;
        String monitorName = "";

        // Four 18-byte descriptor blocks start at offset 54.
        for (int offset = 54; offset <= 108; offset += 18) {
            int pixelClock = (edid[offset] & 0xFF) | ((edid[offset + 1] & 0xFF) << 8);
            if (pixelClock != 0) {
                if (prefW == 0) {
                    int hActiveLow = edid[offset + 2] & 0xFF;
                    int hActiveHigh = (edid[offset + 4] & 0xF0) >> 4;
                    int vActiveLow = edid[offset + 5] & 0xFF;
                    int vActiveHigh = (edid[offset + 7] & 0xF0) >> 4;
                    prefW = hActiveLow | (hActiveHigh << 8);
                    prefH = vActiveLow | (vActiveHigh << 8);
                }
            } else if ((edid[offset + 3] & 0xFF) == 0xFC) {
                monitorName = extractDescriptorText(edid, offset + 5, 13);
            }
        }

        if (monitorName.isBlank()) {
            monitorName = manufacturer + String.format("-%04X", productCode);
        }

        return new ParsedEdid(
                manufacturer,
                productCode,
                week,
                year,
                widthCm,
                heightCm,
                Math.round(diagInches * 10.0) / 10.0,
                prefW,
                prefH,
                monitorName
        );
    }

    private static boolean isUpperAscii(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static String extractDescriptorText(byte[] edid, int start, int len) {
        byte[] slice = new byte[len];
        int actual = 0;
        for (int i = 0; i < len && start + i < edid.length; i++) {
            byte b = edid[start + i];
            if (b == 0x0A || b == 0x00) {
                break;
            }
            slice[actual++] = b;
        }
        return new String(slice, 0, actual, StandardCharsets.US_ASCII).trim();
    }
}
