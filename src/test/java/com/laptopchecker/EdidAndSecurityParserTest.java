package com.laptopchecker;

import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.LockAndPaperworkInfo;
import com.laptopchecker.model.PeripheralModels;
import com.laptopchecker.service.EdidParser;
import com.laptopchecker.service.PeripheralService;
import com.laptopchecker.service.SecurityAndPaperworkService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EdidAndSecurityParserTest {

    @Test
    void parsesStandard128ByteEdid() {
        byte[] edid = new byte[128];
        // PNP ID "AUO": A=1, U=21, O=15 -> (1<<10)|(21<<5)|15 = 0x06AF
        edid[8] = 0x06;
        edid[9] = (byte) 0xAF;
        edid[10] = 0x3C;
        edid[11] = 0x42;
        edid[16] = 14;
        edid[17] = 32; // 1990 + 32 = 2022
        edid[21] = 34; // 34 cm
        edid[22] = 19; // 19 cm -> ~15.3 in

        // First detailed timing at offset 54 -> 1920x1080
        edid[54] = 0x02;
        edid[55] = 0x3A;
        edid[56] = (byte) (1920 & 0xFF);
        edid[58] = (byte) ((1920 >> 8) << 4);
        edid[59] = (byte) (1080 & 0xFF);
        edid[61] = (byte) ((1080 >> 8) << 4);

        // Monitor name descriptor (tag 0xFC) at offset 72
        edid[72] = 0x00;
        edid[73] = 0x00;
        edid[75] = (byte) 0xFC;
        byte[] nameBytes = "B156HAN02.1\n".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nameBytes, 0, edid, 77, nameBytes.length);

        EdidParser.ParsedEdid parsed = EdidParser.parse(edid);
        assertNotNull(parsed);
        assertEquals("AUO", parsed.manufacturerCode());
        assertEquals(2022, parsed.manufactureYear());
        assertEquals(14, parsed.manufactureWeek());
        assertEquals(1920, parsed.preferredWidthPx());
        assertEquals(1080, parsed.preferredHeightPx());
        assertEquals("B156HAN02.1", parsed.monitorName());
        assertTrue(parsed.diagonalInches() > 15.0 && parsed.diagonalInches() < 16.0);
    }

    @Test
    void detectsMdmAutopilotAndBitlockerStates() {
        List<String> notes = new ArrayList<>();
        LockAndPaperworkInfo.LockItem dsClean = SecurityAndPaperworkService.parseDsregCmdOutput(
                "AzureAdJoined : NO\nEnterpriseJoined : NO\nDomainJoined : NO\n", notes);
        assertEquals(DiagnosticSeverity.PASS, dsClean.severity());

        LockAndPaperworkInfo.LockItem dsLocked = SecurityAndPaperworkService.parseDsregCmdOutput(
                "AzureAdJoined : YES\nTenantName : ContosoCorp\nMDMUrl : https://enrollment.manage.microsoft.com\n", notes);
        assertEquals(DiagnosticSeverity.FAIL, dsLocked.severity());

        LockAndPaperworkInfo.LockItem mdmClean = SecurityAndPaperworkService.parseMdmEnrollmentsJson(
                "[{\"ProviderID\":\"LocalOnly\",\"UPN\":\"\",\"DiscoveryUrl\":\"\"},"
                        + "{\"ProviderID\":\"Deploy Authority\",\"UPN\":\"\",\"DiscoveryUrl\":\"\"},"
                        + "{\"ProviderID\":\"Cloud Authority: Local Authority\",\"UPN\":\"\",\"DiscoveryUrl\":\"\"}]", notes);
        assertEquals(DiagnosticSeverity.PASS, mdmClean.severity());

        LockAndPaperworkInfo.LockItem mdmIntune = SecurityAndPaperworkService.parseMdmEnrollmentsJson(
                "[{\"ProviderID\":\"MS DM Server\",\"UPN\":\"user@corp.com\",\"DiscoveryUrl\":\"https://manage.microsoft.com\"}]", notes);
        assertEquals(DiagnosticSeverity.FAIL, mdmIntune.severity());

        LockAndPaperworkInfo.LockItem ap = SecurityAndPaperworkService.parseAutopilotJson(
                "{\"TenantId\":\"1111-2222\",\"TenantDomain\":\"acme.com\"}", notes);
        assertEquals(DiagnosticSeverity.FAIL, ap.severity());

        LockAndPaperworkInfo.LockItem blOn = SecurityAndPaperworkService.parseBitLockerOutput(
                "Volume C:\n    Protection Status:    Protection On\n    Lock Status:          Unlocked\n", notes);
        assertEquals(DiagnosticSeverity.WARN, blOn.severity());

        LockAndPaperworkInfo.LockItem blHome = SecurityAndPaperworkService.parseBitLockerFallbackJson(
                "{\"os\":\"Microsoft Windows 11 Home Single Language\",\"volumes\":[]}", "", notes);
        assertEquals(DiagnosticSeverity.INFO, blHome.severity());

        LockAndPaperworkInfo.LockItem blWmiPass = SecurityAndPaperworkService.parseBitLockerFallbackJson(
                "{\"os\":\"Microsoft Windows 11 Pro\",\"volumes\":[{\"DriveLetter\":\"C:\",\"ProtectionStatus\":0,\"LockStatus\":0}]}",
                "", notes);
        assertEquals(DiagnosticSeverity.PASS, blWmiPass.severity());

        LockAndPaperworkInfo.LockItem blWmiLocked = SecurityAndPaperworkService.parseBitLockerFallbackJson(
                "{\"os\":\"Microsoft Windows 11 Pro\",\"volumes\":[{\"DriveLetter\":\"D:\",\"ProtectionStatus\":1,\"LockStatus\":1}]}",
                "", notes);
        assertEquals(DiagnosticSeverity.FAIL, blWmiLocked.severity());
    }

    @Test
    void parsesNetshWlanAndPnpDevices() {
        String netsh = """
                Name                   : Wi-Fi
                Description            : Intel(R) Wi-Fi 6 AX201 160MHz
                State                  : connected
                SSID                   : Office_5G
                Radio type             : 802.11ax
                Receive rate (Mbps)    : 1201
                Transmit rate (Mbps)   : 1201
                Signal                 : 92%
                """;
        PeripheralModels.WifiStatus wifi = PeripheralService.parseNetshWlanOutput(netsh);
        assertTrue(wifi.adapterPresent());
        assertEquals("Intel(R) Wi-Fi 6 AX201 160MHz", wifi.adapterName());
        assertEquals("802.11ax", wifi.radioType());
        assertEquals(92, wifi.signalPercent());

        String pnpJson = """
                [
                  {"PNPClass":"Camera","Name":"Integrated Camera","Status":"OK","ConfigManagerErrorCode":0,"PNPDeviceID":"USB\\\\VID_04F2"},
                  {"PNPClass":"Bluetooth","Name":"Intel Wireless Bluetooth","Status":"Error","ConfigManagerErrorCode":43,"PNPDeviceID":"USB\\\\VID_8087"}
                ]
                """;
        List<PeripheralModels.PnpDeviceStatus> devs = PeripheralService.parsePnpJson(pnpJson);
        assertEquals(2, devs.size());
        assertEquals(DiagnosticSeverity.PASS, devs.get(0).severity());
        assertEquals(DiagnosticSeverity.FAIL, devs.get(1).severity());
    }
}
