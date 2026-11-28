package com.laptopchecker.model;

public record Finding(
        DiagnosticSeverity severity,
        String category,
        String title,
        String detail
) {
}
