package com.laptopchecker.model;

import java.util.List;

public record LockAndPaperworkInfo(
        String manufacturer,
        String model,
        String sku,
        String serialNumber,
        String matchedLaptopName,
        Integer matchedReleaseYear,
        String expectedSpecSummary,
        String warrantyUrl,
        String onlineWarrantyNote,
        LockItem mdmIntune,
        LockItem autopilot,
        LockItem azureOrDomainJoin,
        LockItem computrace,
        LockItem bitlocker,
        LockItem biosPassword,
        List<String> rawNotes
) {
    public record LockItem(
            String name,
            DiagnosticSeverity severity,
            String statusText,
            String detail
    ) {
    }
}
