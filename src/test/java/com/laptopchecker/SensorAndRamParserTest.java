package com.laptopchecker;

import com.laptopchecker.model.RamModuleInfo;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.service.SensorHelperService;
import com.laptopchecker.service.SystemInfoService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SensorAndRamParserTest {

    @Test
    void parsesSensorHelperSnapshotJson() {
        String json = """
                {
                  "timestampMs": 1700000000000,
                  "cpu": {
                    "name": "Intel Core i5-12400F",
                    "packageTempC": 68.5,
                    "coreTemps": [65.0, 68.5, 64.0],
                    "avgClockMhz": 4000.0,
                    "packagePowerW": 62.4,
                    "thermalThrottle": false
                  },
                  "gpus": [
                    {
                      "name": "NVIDIA GeForce RTX 3060",
                      "vendorId": "10DE",
                      "deviceId": "2503",
                      "vbiosVersion": "94.06.25.00.80",
                      "coreTempC": 71.0,
                      "hotspotTempC": 84.5,
                      "vramTempC": 78.0,
                      "fanRpm": 1850,
                      "fanPwmPct": 62,
                      "powerW": 165.0,
                      "loadPct": 99.0
                    }
                  ],
                  "motherboard": {
                    "name": "B660M PRO",
                    "volt12V": 11.98,
                    "volt5V": 5.02,
                    "volt33V": 3.31,
                    "fansRpm": [1200]
                  },
                  "storages": [
                    { "name": "Samsung 980", "tempC": 42.0, "remainingLifePct": 98.0, "totalWrittenGb": 2100.0 }
                  ],
                  "warnings": []
                }
                """;
        SensorSnapshot snap = SensorHelperService.parseSnapshotJson(json);
        assertEquals(68.5, snap.cpuPackageTempC());
        assertEquals(1, snap.gpus().size());
        assertEquals(84.5, snap.gpus().get(0).hotspotTempC());
        assertEquals(1850.0, snap.gpus().get(0).fanRpm());
        assertEquals(11.98, snap.volt12V());
        assertEquals(1, snap.storages().size());
    }

    @Test
    void parsesWmiRamModulesWithRatedAndConfiguredSpeed() {
        String ramJson = """
                [
                  {
                    "DeviceLocator": "DIMM_A1",
                    "Manufacturer": "Kingston",
                    "PartNumber": "KF3200C16D4/8GX",
                    "SerialNumber": "1234ABCD",
                    "Capacity": 8589934592,
                    "Speed": 3200,
                    "ConfiguredClockSpeed": 2400,
                    "SMBIOSMemoryType": 26
                  },
                  {
                    "DeviceLocator": "DIMM_B1",
                    "Manufacturer": "Kingston",
                    "PartNumber": "KF3200C16D4/8GX",
                    "SerialNumber": "5678EF01",
                    "Capacity": 8589934592,
                    "Speed": 3200,
                    "ConfiguredClockSpeed": 2400,
                    "SMBIOSMemoryType": 26
                  }
                ]
                """;
        List<RamModuleInfo> mods = SystemInfoService.parseWmiRamJson(ramJson);
        assertEquals(2, mods.size());
        assertEquals("DDR4", mods.get(0).memoryType());
        assertEquals(3200, mods.get(0).ratedSpeedMhz());
        assertEquals(2400, mods.get(0).configuredSpeedMhz());
        assertEquals(8.0, mods.get(0).capacityGb(), 0.01);
    }
}
