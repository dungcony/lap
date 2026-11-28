package com.laptopchecker.model;

public record DisplayInfo(
        String deviceName,
        String panelModel,
        String manufacturerCode,
        int manufactureWeek,
        int manufactureYear,
        int widthPx,
        int heightPx,
        int refreshRateHz,
        int bitDepth,
        int physicalWidthCm,
        int physicalHeightCm,
        double diagonalInches,
        Integer currentBrightnessPct
) {
    public String resolutionFormatted() {
        return widthPx + " x " + heightPx + " @ " + refreshRateHz + " Hz";
    }
}
