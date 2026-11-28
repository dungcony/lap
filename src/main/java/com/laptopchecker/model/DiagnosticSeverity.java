package com.laptopchecker.model;

public enum DiagnosticSeverity {
    PASS("ĐẠT"),
    WARN("CẢNH BÁO"),
    FAIL("LỖI / NGUY HIỂM"),
    INFO("THÔNG TIN"),
    UNKNOWN("CHƯA XÁC ĐỊNH");

    private final String labelVi;

    DiagnosticSeverity(String labelVi) {
        this.labelVi = labelVi;
    }

    public String labelVi() {
        return labelVi;
    }
}
