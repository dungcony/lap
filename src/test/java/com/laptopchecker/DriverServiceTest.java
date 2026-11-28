package com.laptopchecker;

import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.DriverModels.CatalogDriverCandidate;
import com.laptopchecker.model.DriverModels.DriverDeviceItem;
import com.laptopchecker.model.DriverModels.DriverIssueType;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.DriverService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DriverServiceTest {

    @Test
    void classifiesMissingBrokenGenericAndHealthyDriversCorrectly() {
        String pnpJson = """
                [
                  {
                    "Name": "NVIDIA GeForce RTX 3060",
                    "PNPClass": "Display",
                    "DeviceID": "PCI\\\\VEN_10DE&DEV_2503",
                    "HardwareID": ["PCI\\\\VEN_10DE&DEV_2503&SUBSYS_14623976", "PCI\\\\VEN_10DE&DEV_2503"],
                    "ErrorCode": 43,
                    "Provider": "NVIDIA",
                    "Version": "31.0.15.5123",
                    "DriverDate": "2024-01-15",
                    "InfName": "oem12.inf"
                  },
                  {
                    "Name": "Microsoft Basic Display Adapter",
                    "PNPClass": "Display",
                    "DeviceID": "PCI\\\\VEN_1002&DEV_73FF",
                    "HardwareID": ["PCI\\\\VEN_1002&DEV_73FF"],
                    "ErrorCode": 0,
                    "Provider": "Microsoft",
                    "Version": "10.0.22621.1",
                    "DriverDate": "2006-06-21",
                    "InfName": "display.inf"
                  },
                  {
                    "Name": "SM Bus Controller",
                    "PNPClass": "",
                    "DeviceID": "PCI\\\\VEN_8086&DEV_7A23",
                    "HardwareID": ["PCI\\\\VEN_8086&DEV_7A23"],
                    "ErrorCode": 28,
                    "Provider": "",
                    "Version": "",
                    "DriverDate": "",
                    "InfName": ""
                  },
                  {
                    "Name": "Intel(R) Wi-Fi 6 AX201 160MHz",
                    "PNPClass": "Net",
                    "DeviceID": "PCI\\\\VEN_8086&DEV_A0F0",
                    "HardwareID": ["PCI\\\\VEN_8086&DEV_A0F0"],
                    "ErrorCode": 0,
                    "Provider": "Intel Corporation",
                    "Version": "22.240.0.6",
                    "DriverDate": "2023-08-01",
                    "InfName": "oem5.inf"
                  }
                ]
                """;
        List<DriverDeviceItem> items = DriverService.parsePnPEntitiesJson(pnpJson);
        assertEquals(4, items.size());

        // Sorted with FAIL issues before PASS.
        assertEquals(DiagnosticSeverity.FAIL, items.get(0).severity());
        assertEquals(DiagnosticSeverity.PASS, items.get(3).severity());

        DriverDeviceItem smBus = items.stream().filter(d -> d.name().contains("SM Bus")).findFirst().orElseThrow();
        assertEquals(DriverIssueType.MISSING_DRIVER, smBus.issueType());
        assertTrue(smBus.decodedVendorChip().contains("Intel"));

        DriverDeviceItem basicGpu = items.stream().filter(d -> d.name().contains("Basic Display")).findFirst().orElseThrow();
        assertEquals(DriverIssueType.GENERIC_OR_WRONG_DRIVER, basicGpu.issueType());
        assertEquals(DiagnosticSeverity.FAIL, basicGpu.severity());

        DriverDeviceItem code43 = items.stream().filter(d -> d.name().contains("RTX 3060")).findFirst().orElseThrow();
        assertEquals(DriverIssueType.BROKEN_DRIVER, code43.issueType());
        assertTrue(code43.diagnosisDetail().contains("Code 43"));
    }

    @Test
    void parsesCatalogSearchHtmlAndDownloadDialogLinks() {
        String searchHtml = """
                <table id="resultsTable">
                  <tr id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_R0">
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C0_R0"></td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C1_R0">
                      <a id='882c2caa-117b-4ded-a9b0-c5bc1355a3a4_link'>NVIDIA Display Driver Update (32.0.16.1088)</a>
                    </td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C2_R0">Windows 11 Client, version 22H2 and later</td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C3_R0">Drivers (Video)</td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C4_R0">7/21/2026</td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C5_R0">32.0.16.1088</td>
                    <td id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_C6_R0">
                      <span id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_size">1178.6 MB</span>
                      <span id="882c2caa-117b-4ded-a9b0-c5bc1355a3a4_originalSize">1235887641</span>
                    </td>
                  </tr>
                </table>
                """;
        List<CatalogDriverCandidate> list = DriverService.parseCatalogSearchHtml(searchHtml);
        assertEquals(1, list.size());
        assertEquals("882c2caa-117b-4ded-a9b0-c5bc1355a3a4", list.get(0).updateId());
        assertEquals("32.0.16.1088", list.get(0).version());
        assertEquals(1235887641L, list.get(0).sizeBytes());

        String dialogHtml = """
                downloadInformation[0].files[0].url = 'https://catalog.s.download.windowsupdate.com/c/msdownload/update/driver/drvs/2026/09/test_driver.cab';
                """;
        List<String> urls = DriverService.parseCatalogDownloadUrls(dialogHtml);
        assertEquals(1, urls.size());
        assertTrue(urls.get(0).endsWith(".cab"));
    }

    @Test
    void buildsCatalogQueriesAndVendorSupportUrl() {
        DriverDeviceItem nvItem = new DriverDeviceItem(
                "Video Controller", "Display", "PCI\\VEN_10DE&DEV_2503&SUBSYS_1234",
                List.of("PCI\\VEN_10DE&DEV_2503&SUBSYS_1234"),
                "NVIDIA", 28, "", "", "", "",
                DriverIssueType.MISSING_DRIVER, DiagnosticSeverity.FAIL, "Code 28");

        List<String> queries = DriverService.buildCatalogSearchQueries(nvItem);
        assertEquals(2, queries.size());
        assertEquals("PCI\\VEN_10DE&DEV_2503", queries.get(1));
        assertTrue(DriverService.buildVendorDriverUrl(nvItem, null).contains("nvidia.com"));

        DriverDeviceItem oemItem = new DriverDeviceItem(
                "Base System Device", "System", "PCI\\VEN_1234&DEV_5678",
                List.of("PCI\\VEN_1234&DEV_5678"),
                "Vendor 1234", 28, "", "", "", "",
                DriverIssueType.MISSING_DRIVER, DiagnosticSeverity.FAIL, "Code 28");
        SystemOverview dell = new SystemOverview(SystemOverview.DeviceType.LAPTOP,
                "Dell Inc.", "Latitude 5420", "", "TAG123", "", "", "", "", "", "", 0, true);
        assertTrue(DriverService.buildVendorDriverUrl(oemItem, dell).contains("TAG123"));
    }
}
