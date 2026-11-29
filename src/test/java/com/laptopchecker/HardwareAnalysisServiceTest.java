package com.laptopchecker;

import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.Finding;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.RamModuleInfo;
import com.laptopchecker.model.StressModels;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.HardwareAnalysisService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HardwareAnalysisServiceTest {

    private final HardwareAnalysisService service = new HardwareAnalysisService();

    @Test
    void detectsFakeGpuWhenNameAndPciIdMismatch() {
        GpuInfo fakeRtx3060 = new GpuInfo(
                "NVIDIA GeForce RTX 3060",
                "10DE",
                "1401", // Actually GTX 960
                "00000000",
                2048,
                "472.12",
                "84.06.26.00.01",
                "PCIe Gen3 x16",
                true
        );
        List<Finding> findings = service.analyzeGpuFakeAndSpecs(List.of(fakeRtx3060), false);
        assertTrue(findings.stream().anyMatch(f -> f.severity() == DiagnosticSeverity.FAIL
                && f.title().contains("FAKE")));
    }

    @Test
    void detectsFakeVramMismatchOnRealPciId() {
        GpuInfo badVram1050Ti = new GpuInfo(
                "NVIDIA GeForce GTX 1050 Ti",
                "10DE",
                "1C82",
                "0000",
                1024, // GTX 1050 Ti must be 4096 MB
                "551.23",
                "",
                "",
                true
        );
        List<Finding> findings = service.analyzeGpuFakeAndSpecs(List.of(badVram1050Ti), false);
        assertTrue(findings.stream().anyMatch(f -> f.severity() == DiagnosticSeverity.FAIL
                && f.title().contains("VRAM")));
    }

    @Test
    void passesValidRtx3060() {
        GpuInfo valid3060 = new GpuInfo(
                "NVIDIA GeForce RTX 3060",
                "10DE",
                "2503",
                "14623976",
                12288,
                "560.94",
                "94.06.25.00.80",
                "PCIe Gen4 x16",
                true
        );
        List<Finding> findings = service.analyzeGpuFakeAndSpecs(List.of(valid3060), false);
        assertTrue(findings.stream().anyMatch(f -> f.severity() == DiagnosticSeverity.PASS));
    }

    @Test
    void analyzesRamCompatibilityBottleneckAndLaptopBaseline() {
        SystemOverview laptop = new SystemOverview(
                SystemOverview.DeviceType.LAPTOP,
                "Dell Inc.", "Latitude 5420", "0A22", "ABC1234",
                "Dell", "0M51", "1.25.0", "2023-05-01", "Windows 11", "22631", 500, true
        );
        CpuInfo cpu = new CpuInfo("11th Gen Intel(R) Core(TM) i5-1145G7", "GenuineIntel", "id", 4, 8, 2600, 4400);
        List<RamModuleInfo> rams = List.of(
                new RamModuleInfo("DIMM A", "SK Hynix", "HMA81GS6DJR8N", "111", 8L * 1024 * 1024 * 1024, "DDR4", 3200, 2133)
        );
        BatteryInfo badBat = new BatteryInfo(true, "DELL", "BYD", "Li-Ion",
                25000, 22000, 15000, 68.0, 12.0, 120, 11400, "AC", DiagnosticSeverity.PASS, "OK");

        List<Finding> findings = service.analyzeSystemCompatibilityAndBaseline(
                laptop, cpu, rams, List.of(), List.of(), badBat);

        assertTrue(findings.stream().anyMatch(f -> f.title().contains("Single-Channel")));
        assertTrue(findings.stream().anyMatch(f -> f.title().contains("thấp hơn xung định mức")));
        assertTrue(findings.stream().anyMatch(f -> f.title().contains("Khớp dòng máy")));
        assertTrue(findings.stream().anyMatch(f -> f.title().contains("Pin thiết kế")));

        SystemOverview ideapad = new SystemOverview(
                SystemOverview.DeviceType.LAPTOP,
                "LENOVO", "81WE", "LENOVO_MT_81WE_BU_idea_FM_IdeaPad 3 15IIL05", "PF27MFHP",
                "", "", "", "", "Windows 11", "26200", 500, true
        );
        BatteryInfo missingDesignBat = new BatteryInfo(true, "L16L2PB3", "", "Li-Ion",
                0, 20080, 15000, 75.0, -1.0, 1049, 7500, "AC", DiagnosticSeverity.WARN, "No design");
        List<Finding> estFindings = service.analyzeSystemCompatibilityAndBaseline(
                ideapad, cpu, rams, List.of(), List.of(), missingDesignBat);
        assertTrue(estFindings.stream().anyMatch(f -> f.severity() == DiagnosticSeverity.FAIL
                && f.title().contains("ước tính chai")));
    }

    @Test
    void assessesHighMiningRiskAndFailingPsu() {
        GpuInfo rx580 = new GpuInfo("Radeon RX 580 Series", "1002", "67DF", "", 8192, "23.1", "mod-v2", "", true);
        CpuInfo cpu = new CpuInfo("Intel Core i7-13700K", "Intel", "", 16, 24, 3400, 5400);

        List<StressModels.StressSample> samples = List.of(
                new StressModels.StressSample(10, 82.0, 4800.0, 180.0, 87.0, 114.0, 106.0, 1340.0, 300.0, 75.0, 175.0, 99.0, 11.20, 4.95, 3.30, false)
        );

        StressModels.MiningRiskAssessment mr = service.assessMiningRisk(List.of(rx580), samples);
        assertEquals(DiagnosticSeverity.FAIL, mr.severity());
        assertTrue(mr.riskScore() >= 55);

        StressModels.PsuAssessment psu = service.assessPsu(cpu, List.of(rx580), samples);
        assertEquals(DiagnosticSeverity.FAIL, psu.severity());
        assertTrue(psu.recommendedPsuWatts() >= 650);

        CpuInfo laptopCpu = new CpuInfo("Intel(R) Core(TM) i3-1005G1 CPU @ 1.20GHz", "Intel", "", 2, 4, 1200, 3400);
        GpuInfo laptopIgpu = new GpuInfo("Intel(R) UHD Graphics", "8086", "8A56", "", 1024, "30.0", "", "", false);
        StressModels.PsuAssessment laptopPsu = service.assessPsu(laptopCpu, List.of(laptopIgpu), List.of(), true);
        assertEquals(DiagnosticSeverity.INFO, laptopPsu.severity());
        assertTrue(laptopPsu.recommendedPsuWatts() <= 135);
        assertFalse(laptopPsu.summary().contains("450W"));
        assertTrue(laptopPsu.summary().contains("Laptop"));
    }
}
