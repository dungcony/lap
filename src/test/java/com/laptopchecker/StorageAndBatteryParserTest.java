package com.laptopchecker;

import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.StorageBenchmarkResult;
import com.laptopchecker.model.StorageDriveInfo;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.BatteryService;
import com.laptopchecker.service.StorageService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StorageAndBatteryParserTest {

    @Test
    void parsesNvmeSmartctlJsonAccurately() {
        String nvmeJson = """
                {
                  "device": { "protocol": "NVMe" },
                  "model_name": "Samsung SSD 980 PRO 1TB",
                  "serial_number": "S5GXNX0R123456",
                  "firmware_version": "5B2QGXA7",
                  "user_capacity": { "bytes": 1000204886016 },
                  "smart_status": { "passed": true },
                  "temperature": { "current": 41 },
                  "power_on_time": { "hours": 1420 },
                  "nvme_smart_health_information_log": {
                    "percentage_used": 3,
                    "data_units_written": 25000000,
                    "media_errors": 0
                  }
                }
                """;
        StorageService.SmartctlData data = StorageService.parseSmartctlDetailJson("/dev/nvme0", nvmeJson);
        assertNotNull(data);
        assertTrue(data.isNvme);
        assertEquals(Boolean.TRUE, data.passed);
        assertEquals(41, data.temperatureC);
        assertEquals(1420L, data.powerOnHours);
        assertEquals(97, data.healthRemainingPct);
        assertEquals(12800.0, data.totalWrittenGb, 1.0);
    }

    @Test
    void parsesSataSmartctlJsonAndDetectsBadSectors() {
        String sataJson = """
                {
                  "device": { "protocol": "ATA" },
                  "model_name": "Kingston SA400S37240G",
                  "serial_number": "50026B768211111",
                  "user_capacity": { "bytes": 240057409536 },
                  "smart_status": { "passed": true },
                  "ata_smart_attributes": {
                    "table": [
                      { "id": 5, "value": 98, "raw": { "value": 4 } },
                      { "id": 9, "value": 99, "raw": { "value": 850 } },
                      { "id": 231, "value": 82, "raw": { "value": 82 } },
                      { "id": 241, "value": 100, "raw": { "value": 4000000000 } }
                    ]
                  }
                }
                """;
        StorageService.SmartctlData data = StorageService.parseSmartctlDetailJson("/dev/sda", sataJson);
        assertNotNull(data);
        assertFalse(data.isNvme);
        assertEquals(4L, data.mediaOrReallocatedErrors);
        assertEquals(850L, data.powerOnHours);
        assertEquals(82, data.healthRemainingPct);
        assertTrue(data.totalWrittenGb > 2000.0);
    }

    @Test
    void detectsModelCapacityMismatchAndDegradedSpeed() {
        var mismatch = StorageService.detectModelCapacityMismatch("Samsung PM991 256GB", 2_000_000_000_000L);
        assertTrue(mismatch.isPresent());

        StorageDriveInfo drive = new StorageDriveInfo(
                "PhysicalDrive0", "C:", "Samsung SSD 980 PRO 1TB", "SER", "FW",
                "NVMe", "NVME_PCIE4_X4", 1_000_000_000_000L, true, 40, 100L, 500.0, 99, 0L,
                "PCIe Gen4", List.of(), DiagnosticSeverity.PASS, "OK"
        );
        StorageBenchmarkResult slow = StorageService.evaluateBenchmark(drive, 1024L * 1024 * 1024, 1500.0, 900.0);
        assertEquals(DiagnosticSeverity.FAIL, slow.severity());

        StorageBenchmarkResult healthy = StorageService.evaluateBenchmark(drive, 1024L * 1024 * 1024, 6500.0, 4800.0);
        assertEquals(DiagnosticSeverity.PASS, healthy.severity());
    }

    @Test
    void deterministicBlockVerificationCatchesTamperedFakeSectors() {
        byte[] block = new byte[64 * 1024];
        long seed = 0x123456789ABCDEF0L;
        StorageService.fillDeterministicBlock(block, 4096L * 100, seed);
        assertEquals(-1, StorageService.verifyDeterministicBlock(block, 4096L * 100, seed));

        // Corrupt a sector at offset 8192 to simulate fake wrap-around.
        block[8192 + 128] ^= 0x5A;
        assertEquals(8192, StorageService.verifyDeterministicBlock(block, 4096L * 100, seed));
    }

    @Test
    void parsesBatteryStatesForDesktopAndLaptop() {
        BatteryInfo desktop = BatteryService.parseWindowsBatteryJson("{\"present\":false}");
        assertFalse(desktop.present());
        assertEquals(DiagnosticSeverity.INFO, desktop.severity());

        BatteryInfo worn = BatteryService.parseWindowsBatteryJson("""
                {
                  "present": true,
                  "name": "L19C4P71",
                  "manufacturer": "SMP",
                  "chemistry": "6",
                  "designMwh": 50000,
                  "fullMwh": 28000,
                  "remainingMwh": 14000,
                  "chargePct": 50.0,
                  "cycleCount": 620,
                  "voltageMv": 15200,
                  "charging": false,
                  "discharging": true,
                  "powerOnline": false
                }
                """);
        assertTrue(worn.present());
        assertEquals(44.0, worn.wearPercent(), 0.2);
        assertEquals(DiagnosticSeverity.FAIL, worn.severity());

        BatteryInfo missingDesign = BatteryService.parseWindowsBatteryJson("""
                {
                  "present": true,
                  "name": "L15L2PB3",
                  "manufacturer": "",
                  "chemistry": "6",
                  "designMwh": 0,
                  "fullMwh": 29980,
                  "remainingMwh": 20000,
                  "chargePct": 66.7,
                  "cycleCount": 1049,
                  "voltageMv": 7500,
                  "charging": false,
                  "discharging": true,
                  "powerOnline": false
                }
                """);
        assertTrue(missingDesign.present());
        assertTrue(missingDesign.wearPercent() < 0);
        assertEquals(DiagnosticSeverity.WARN, missingDesign.severity());
        assertTrue(missingDesign.verdict().contains("1049"));

        String reportXml = """
                <BatteryReport xmlns="http://schemas.microsoft.com/battery/2012">
                  <Batteries>
                    <Battery>
                      <Id>L16L2PB3</Id>
                      <Manufacturer>SMP</Manufacturer>
                      <Chemistry>LiP</Chemistry>
                      <DesignCapacity>35000</DesignCapacity>
                      <FullChargeCapacity>20080</FullChargeCapacity>
                      <CycleCount>1049</CycleCount>
                    </Battery>
                  </Batteries>
                </BatteryReport>
                """;
        BatteryService.BatteryReportData parsedReport = BatteryService.parseBatteryReportXml(reportXml, "L16L2PB3");
        assertNotNull(parsedReport);
        assertEquals(35000, parsedReport.designCapacityMwh());
        assertEquals(20080, parsedReport.fullChargeCapacityMwh());
        assertEquals(1049, parsedReport.cycleCount());

        BatteryInfo oshiFallback = new BatteryInfo(true, "L16L2PB3", "SMP", "Li-Po",
                35000, 20080, 15000, 74.7, 42.6, 1049, 7500, "Đang sạc", DiagnosticSeverity.FAIL, "Pin chai nặng");
        BatteryInfo merged = BatteryService.mergeMissingBatteryFields(missingDesign, oshiFallback);
        assertEquals(35000, merged.designCapacityMwh());
        assertEquals(29980, merged.fullChargeCapacityMwh());
        assertEquals(14.3, merged.wearPercent(), 0.2);

        SystemOverview ideapad = new SystemOverview(SystemOverview.DeviceType.LAPTOP,
                "LENOVO", "81WE", "LENOVO_MT_81WE_BU_idea_FM_IdeaPad 3 15IIL05", "PF27MFHP",
                "", "", "", "", "", "", 0L, true);
        var est = BatteryService.estimateWearRangeFromModel(missingDesign, ideapad);
        assertTrue(est.isPresent());
        assertEquals(35, est.get().expectedWhMin());
        assertEquals(45, est.get().expectedWhMax());
        assertTrue(est.get().minWearPct() >= 14.0 && est.get().maxWearPct() <= 35.0);
    }
}
