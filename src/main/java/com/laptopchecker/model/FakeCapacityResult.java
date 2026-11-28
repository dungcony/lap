package com.laptopchecker.model;

public record FakeCapacityResult(
        String driveRoot,
        long targetBytes,
        long verifiedBytes,
        boolean completedWithoutError,
        boolean fakeDetected,
        Long failureOffsetBytes,
        String detailMessage
) {
}
