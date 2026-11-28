package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.db.SpecDatabase;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.LockAndPaperworkInfo;
import com.laptopchecker.model.LockAndPaperworkInfo.LockItem;
import com.laptopchecker.model.SystemOverview;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class SecurityAndPaperworkService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public LockAndPaperworkInfo inspect(SystemOverview overview) {
        String mfg = overview != null ? overview.manufacturer() : "";
        String model = overview != null ? overview.model() : "";
        String sku = overview != null ? overview.sku() : "";
        String serial = overview != null ? overview.serialNumber() : "";

        Optional<SpecDatabase.LaptopSpecEntry> matched = SpecDatabase.getInstance().findLaptopSpec(mfg, model, sku);
        String matchedName = matched.map(SpecDatabase.LaptopSpecEntry::modelName).orElse("Chưa có mẫu khớp trong DB offline");
        Integer releaseYear = matched.map(SpecDatabase.LaptopSpecEntry::releaseYear).orElse(null);
        String expectedSummary = matched.map(s -> String.format(
                "RAM: %s (%s GB) | Ổ cứng: %s GB | Pin gốc: %d–%d Wh",
                s.ramType(), s.expectedRamGbOptions(), s.expectedStorageGbOptions(),
                s.expectedBatteryWhMin(), s.expectedBatteryWhMax()))
                .orElse("Dùng thông số phần cứng thực tế từ các tab kiểm tra.");

        String warrantyUrl = buildWarrantyUrl(mfg, serial, matched.map(SpecDatabase.LaptopSpecEntry::warrantyUrlTemplate).orElse(null));
        String onlineNote = tryQuickLenovoOnlineLookup(mfg, serial);

        List<String> notes = new ArrayList<>();
        LockItem mdm = checkMdmAndIntune(notes);
        LockItem autopilot = checkAutopilot(notes);
        LockItem join = checkDsregJoin(notes);
        LockItem computrace = checkComputrace(notes);
        LockItem bitlocker = checkBitLocker(notes);
        LockItem biosPwd = checkVendorBiosPassword(mfg);

        return new LockAndPaperworkInfo(
                mfg,
                model,
                sku,
                serial,
                matchedName,
                releaseYear,
                expectedSummary,
                warrantyUrl,
                onlineNote,
                mdm,
                autopilot,
                join,
                computrace,
                bitlocker,
                biosPwd,
                notes
        );
    }

    public static String buildWarrantyUrl(String manufacturer, String serial, String template) {
        String cleanSerial = serial == null ? "" : URLEncoder.encode(serial.trim(), StandardCharsets.UTF_8);
        if (template != null && !template.isBlank()) {
            return template.replace("{SERIAL}", cleanSerial);
        }
        String m = manufacturer == null ? "" : manufacturer.toUpperCase(Locale.ROOT);
        if (m.contains("DELL")) {
            return "https://www.dell.com/support/home/en-us/product-support/servicetag/" + cleanSerial + "/overview";
        }
        if (m.contains("LENOVO")) {
            return "https://pcsupport.lenovo.com/warrantyLookup?sn=" + cleanSerial;
        }
        if (m.contains("HP") || m.contains("HEWLETT")) {
            return "https://support.hp.com/us-en/check-warranty";
        }
        if (m.contains("ASUS")) {
            return "https://www.asus.com/support/warranty-status-inquiry/";
        }
        if (m.contains("ACER")) {
            return "https://www.acer.com/us-en/support/warranty/warranty-information";
        }
        if (m.contains("MSI")) {
            return "https://www.msi.com/support";
        }
        return "https://www.google.com/search?q=" + URLEncoder.encode((manufacturer + " warranty check " + serial).trim(), StandardCharsets.UTF_8);
    }

    private String tryQuickLenovoOnlineLookup(String manufacturer, String serial) {
        if (manufacturer == null || !manufacturer.toUpperCase(Locale.ROOT).contains("LENOVO")
                || serial == null || serial.isBlank() || serial.equalsIgnoreCase("Default string")) {
            return "Bấm nút bên dưới để tự động copy Serial và mở trang tra bảo hành/cấu hình xuất xưởng chính hãng.";
        }
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            String url = "https://pcsupport.lenovo.com/us/en/api/v4/mse/getproducts?productId="
                    + URLEncoder.encode(serial.trim(), StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .header("User-Agent", "Mozilla/5.0")
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200 && resp.body() != null && !resp.body().isBlank()) {
                JsonNode arr = MAPPER.readTree(resp.body());
                if (arr.isArray() && !arr.isEmpty()) {
                    String name = arr.get(0).path("Name").asText("");
                    String id = arr.get(0).path("Id").asText("");
                    if (!name.isBlank()) {
                        return "Tra nhanh từ Lenovo Support: " + name + (id.isBlank() ? "" : " (" + id + ")");
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "Không gọi được endpoint tự động (offline hoặc bị hãng giới hạn) — dùng nút mở web chính hãng bên dưới.";
    }

    private LockItem checkDsregJoin(List<String> notes) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("Azure AD / Domain Join", DiagnosticSeverity.UNKNOWN,
                    "Chưa kiểm tra", "Chỉ hỗ trợ trên Windows.");
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(List.of("dsregcmd", "/status"), Duration.ofSeconds(6));
        if (res.stdout().isBlank()) {
            return new LockItem("Azure AD / Domain Join", DiagnosticSeverity.UNKNOWN,
                    "Không đọc được dsregcmd", res.stderr());
        }
        return parseDsregCmdOutput(res.stdout(), notes);
    }

    public static LockItem parseDsregCmdOutput(String stdout, List<String> notes) {
        Map<String, String> fields = new HashMap<>();
        for (String line : stdout.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim();
                String v = line.substring(colon + 1).trim();
                fields.put(k, v);
            }
        }

        boolean azureJoined = "YES".equalsIgnoreCase(fields.get("AzureAdJoined"));
        boolean enterpriseJoined = "YES".equalsIgnoreCase(fields.get("EnterpriseJoined"));
        boolean domainJoined = "YES".equalsIgnoreCase(fields.get("DomainJoined"));
        String tenantName = fields.getOrDefault("TenantName", "");
        String mdmUrl = fields.getOrDefault("MDMUrl", "");

        if (azureJoined || enterpriseJoined || domainJoined || !mdmUrl.isBlank()) {
            StringBuilder detail = new StringBuilder("Phát hiện máy vẫn đang liên kết tổ chức: ");
            if (azureJoined) detail.append("AzureAdJoined=YES ");
            if (enterpriseJoined) detail.append("EnterpriseJoined=YES ");
            if (domainJoined) detail.append("DomainJoined=YES ");
            if (!tenantName.isBlank()) detail.append("| Tenant: ").append(tenantName).append(' ');
            if (!mdmUrl.isBlank()) detail.append("| MDM: ").append(mdmUrl);
            notes.add(detail.toString());
            return new LockItem("Azure AD / Domain Join", DiagnosticSeverity.FAIL,
                    "ĐANG DÍNH TỔ CHỨC", detail.toString().trim());
        }

        return new LockItem("Azure AD / Domain Join", DiagnosticSeverity.PASS,
                "Sạch (Không Join Domain/Entra)", "AzureAdJoined=NO, DomainJoined=NO, EnterpriseJoined=NO.");
    }

    private LockItem checkMdmAndIntune(List<String> notes) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("MDM / Microsoft Intune", DiagnosticSeverity.UNKNOWN,
                    "Chưa kiểm tra", "Chỉ hỗ trợ trên Windows.");
        }
        String ps = """
                $items = Get-ChildItem -Path 'HKLM:\\SOFTWARE\\Microsoft\\Enrollments' -ErrorAction SilentlyContinue |
                  ForEach-Object {
                    $p = Get-ItemProperty -Path $_.PSPath -ErrorAction SilentlyContinue
                    if ($p -and ($p.ProviderID -or $p.DiscoveryServiceFullURL -or $p.UPN)) {
                      [PSCustomObject]@{
                        ProviderID = [string]$p.ProviderID
                        UPN = [string]$p.UPN
                        DiscoveryUrl = [string]$p.DiscoveryServiceFullURL
                        AADResourceID = [string]$p.AADResourceID
                        EnrollmentState = [int]$p.EnrollmentState
                        EnrollmentType = [int]$p.EnrollmentType
                      }
                    }
                  }
                $items | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(6));
        return parseMdmEnrollmentsJson(res.stdout(), notes);
    }

    public static LockItem parseMdmEnrollmentsJson(String json, List<String> notes) {
        if (json == null || json.isBlank()) {
            return new LockItem("MDM / Microsoft Intune", DiagnosticSeverity.PASS,
                    "Không có MDM Enrollment", "Không phát hiện cấu hình quản lý Intune/MDM trong Registry.");
        }
        List<String> activeProviders = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                collectActiveMdm(root, activeProviders);
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    collectActiveMdm(n, activeProviders);
                }
            }
        } catch (Exception ignored) {
        }

        if (!activeProviders.isEmpty()) {
            String detail = "Phát hiện đăng ký MDM: " + String.join("; ", activeProviders);
            notes.add(detail);
            return new LockItem("MDM / Microsoft Intune", DiagnosticSeverity.FAIL,
                    "CÓ QUẢN LÝ MDM / INTUNE", detail);
        }
        return new LockItem("MDM / Microsoft Intune", DiagnosticSeverity.PASS,
                "Không có MDM Enrollment", "Không phát hiện MDM doanh nghiệp hoạt động.");
    }

    private static void collectActiveMdm(JsonNode n, List<String> out) {
        String provider = n.path("ProviderID").asText("").trim();
        String upn = n.path("UPN").asText("").trim();
        String url = n.path("DiscoveryUrl").asText("").trim();
        String aadResource = n.path("AADResourceID").asText("").trim();
        int state = n.has("EnrollmentState") ? n.path("EnrollmentState").asInt(1) : 1;

        // Ignore inactive entries or built-in Windows local/provisioning authorities without enterprise MDM identity.
        if (state <= 0 && upn.isBlank() && url.isBlank()) {
            return;
        }
        String lowerProvider = provider.toLowerCase(Locale.ROOT);
        boolean isBuiltInLocalAuthority = lowerProvider.equals("localonly")
                || lowerProvider.equals("deploy authority")
                || lowerProvider.contains("local authority")
                || lowerProvider.equals("wmi_bridge_server");
        if (isBuiltInLocalAuthority && upn.isBlank() && url.isBlank() && aadResource.isBlank()) {
            return;
        }
        if (provider.isBlank() && url.isBlank() && upn.isBlank()) {
            return;
        }
        String desc = (provider.isBlank() ? "MDM" : provider)
                + (!upn.isBlank() ? " (" + upn + ")" : "")
                + (!url.isBlank() ? " [" + url + "]" : "");
        out.add(desc);
    }

    private LockItem checkAutopilot(List<String> notes) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("Windows Autopilot", DiagnosticSeverity.UNKNOWN,
                    "Chưa kiểm tra", "Chỉ hỗ trợ trên Windows.");
        }
        String ps = """
                $ap = Get-ItemProperty -Path 'HKLM:\\SOFTWARE\\Microsoft\\Provisioning\\Diagnostics\\AutoPilot' -ErrorAction SilentlyContinue
                if (-not $ap) { '{}'; exit 0 }
                [PSCustomObject]@{
                  TenantId = [string]$ap.CloudAssignedTenantId
                  TenantDomain = [string]$ap.CloudAssignedTenantDomain
                  OobeConfig = [string]$ap.CloudAssignedOobeConfig
                } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(6));
        return parseAutopilotJson(res.stdout(), notes);
    }

    public static LockItem parseAutopilotJson(String json, List<String> notes) {
        if (json == null || json.isBlank()) {
            return new LockItem("Windows Autopilot", DiagnosticSeverity.PASS,
                    "Không có profile Autopilot", "Không thấy Tenant Autopilot lưu trên máy.");
        }
        try {
            JsonNode n = MAPPER.readTree(json);
            String tid = n.path("TenantId").asText("").trim();
            String domain = n.path("TenantDomain").asText("").trim();
            if (!tid.isBlank() || !domain.isBlank()) {
                String detail = "CẢNH BÁO NGUY HIỂM: Máy gắn Windows Autopilot (Tenant: "
                        + (domain.isBlank() ? tid : domain + " / " + tid)
                        + "). Ngay cả khi cài lại Windows vẫn có thể bị khóa đăng nhập vào công ty cũ khi kết nối Internet!";
                notes.add(detail);
                return new LockItem("Windows Autopilot", DiagnosticSeverity.FAIL,
                        "DÍNH AUTOPILOT DOANH NGHIỆP", detail);
            }
        } catch (Exception ignored) {
        }
        return new LockItem("Windows Autopilot", DiagnosticSeverity.PASS,
                "Không có profile Autopilot", "Lưu ý: nếu máy chưa kết nối mạng sau khi cài Win trắng, hãy thử kết nối Wi-Fi ở màn hình thiết lập.");
    }

    private LockItem checkComputrace(List<String> notes) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("Computrace / Absolute", DiagnosticSeverity.UNKNOWN,
                    "Chưa kiểm tra", "Chỉ hỗ trợ trên Windows.");
        }
        String ps = """
                $svc = Get-Service -Name 'rpcnet','rpcnetp','ctes' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Name
                $files = @("$env:SystemRoot\\System32\\rpcnet.exe","$env:SystemRoot\\System32\\rpcnetp.exe") | Where-Object { Test-Path $_ }
                [PSCustomObject]@{ Services=@($svc); Files=@($files) } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(6));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return new LockItem("Computrace / Absolute", DiagnosticSeverity.PASS,
                    "Không phát hiện tiến trình", "Không thấy rpcnet/Absolute chạy trong Windows (vẫn nên kiểm tra thêm mục Security -> Computrace trong BIOS).");
        }
        try {
            JsonNode root = MAPPER.readTree(res.stdout());
            boolean hasSvc = root.path("Services").isArray() && !root.path("Services").isEmpty();
            boolean hasFiles = root.path("Files").isArray() && !root.path("Files").isEmpty();
            if (hasSvc || hasFiles) {
                String msg = "Phát hiện thành phần Absolute/Computrace (rpcnet) trên máy — kiểm tra ngay trong BIOS xem Computrace có đang Activated không!";
                notes.add(msg);
                return new LockItem("Computrace / Absolute", DiagnosticSeverity.FAIL,
                        "PHÁT HIỆN COMPUTRACE", msg);
            }
        } catch (Exception ignored) {
        }
        return new LockItem("Computrace / Absolute", DiagnosticSeverity.PASS,
                "Không phát hiện rpcnet", "Không có service Absolute/Computrace đang chạy trên Windows.");
    }

    private LockItem checkBitLocker(List<String> notes) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("BitLocker Encryption", DiagnosticSeverity.UNKNOWN,
                    "Chưa kiểm tra", "Chỉ hỗ trợ trên Windows.");
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(List.of("manage-bde", "-status"), Duration.ofSeconds(6));
        String stdoutLower = res.stdout().toLowerCase(Locale.ROOT);
        if (res.isSuccess() && (stdoutLower.contains("protection status") || stdoutLower.contains("volume "))) {
            return parseBitLockerOutput(res.stdout(), notes);
        }

        String ps = """
                $os = (Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue).Caption
                $vols = @(Get-CimInstance -Namespace 'root\\cimv2\\security\\microsoftvolumeencryption' -ClassName Win32_EncryptableVolume -ErrorAction SilentlyContinue |
                  ForEach-Object {
                    $ls = 0
                    try {
                      $lr = Invoke-CimMethod -InputObject $_ -MethodName GetLockStatus -ErrorAction SilentlyContinue
                      if ($lr -and $lr.ReturnValue -eq 0) { $ls = [int]$lr.LockStatus }
                    } catch {}
                    [PSCustomObject]@{
                      DriveLetter = [string]$_.DriveLetter
                      ProtectionStatus = [int]$_.ProtectionStatus
                      LockStatus = $ls
                      ConversionStatus = [int]$_.ConversionStatus
                    }
                  })
                if ($vols.Count -eq 0 -and (Get-Command Get-BitLockerVolume -ErrorAction SilentlyContinue)) {
                  $vols = @(Get-BitLockerVolume -ErrorAction SilentlyContinue |
                    Select-Object @{N='DriveLetter';E={$_.MountPoint}}, @{N='ProtectionStatus';E={[int]$_.ProtectionStatus}}, @{N='LockStatus';E={[int]$_.LockStatus}}, @{N='ConversionStatus';E={[int]$_.VolumeStatus}})
                }
                [PSCustomObject]@{ os = [string]$os; volumes = $vols } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult psRes = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(8));
        String errHint = !res.stderr().isBlank() ? res.stderr().trim() : res.stdout().trim();
        return parseBitLockerFallbackJson(psRes.stdout(), errHint, notes);
    }

    public static LockItem parseBitLockerFallbackJson(String json, String manageBdeErr, List<String> notes) {
        String osCaption = "";
        if (json != null && !json.isBlank()) {
            try {
                JsonNode root = MAPPER.readTree(json);
                osCaption = root.path("os").asText("").trim();
                JsonNode vols = root.path("volumes");
                List<JsonNode> volList = new ArrayList<>();
                if (vols.isArray()) {
                    vols.forEach(volList::add);
                } else if (vols.isObject() && !vols.isEmpty()) {
                    volList.add(vols);
                }

                if (!volList.isEmpty()) {
                    boolean lockedVolume = false;
                    boolean protectionOn = false;
                    for (JsonNode v : volList) {
                        if (v.path("LockStatus").asInt(0) == 1) {
                            lockedVolume = true;
                        }
                        if (v.path("ProtectionStatus").asInt(0) == 1) {
                            protectionOn = true;
                        }
                    }
                    if (lockedVolume) {
                        notes.add("Có phân vùng BitLocker / Device Encryption đang bị khóa (Locked).");
                        return new LockItem("BitLocker Encryption", DiagnosticSeverity.FAIL,
                                "CÓ Ổ ĐANG KHÓA BITLOCKER", "Yêu cầu người bán mở khóa và tắt mã hóa trước khi nhận máy.");
                    }
                    if (protectionOn) {
                        return new LockItem("BitLocker Encryption", DiagnosticSeverity.WARN,
                                "Đang bật mã hóa ổ đĩa (Protection On)",
                                "Yêu cầu người bán cung cấp Recovery Key hoặc tắt BitLocker / Device Encryption trước khi bàn giao.");
                    }
                    return new LockItem("BitLocker Encryption", DiagnosticSeverity.PASS,
                            "Đã tắt (Protection Off)", "Không có ổ đĩa nào bị khóa mã hóa BitLocker.");
                }
            } catch (Exception ignored) {
            }
        }

        if (osCaption.toLowerCase(Locale.ROOT).contains("home")) {
            return new LockItem("BitLocker Encryption", DiagnosticSeverity.INFO,
                    "Windows Home (Không có BitLocker Pro)",
                    osCaption + " không tích hợp đầy đủ manage-bde; nếu bật Device Encryption hãy tắt trong Windows Settings -> Privacy & security.");
        }
        String detail = (manageBdeErr != null && !manageBdeErr.isBlank())
                ? "Lỗi manage-bde/WMI: " + manageBdeErr
                : "Không truy vấn được trạng thái BitLocker qua manage-bde lẫn WMI.";
        return new LockItem("BitLocker Encryption", DiagnosticSeverity.UNKNOWN,
                "Không đọc được trạng thái BitLocker", detail);
    }

    public static LockItem parseBitLockerOutput(String stdout, List<String> notes) {
        boolean protectionOn = false;
        boolean lockedVolume = false;
        for (String line : stdout.split("\\R")) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("protection status") && lower.contains("protection on")) {
                protectionOn = true;
            }
            if (lower.contains("lock status") && lower.contains("locked") && !lower.contains("unlocked")) {
                lockedVolume = true;
            }
        }
        if (lockedVolume) {
            notes.add("Có phân vùng BitLocker đang bị khóa (Locked).");
            return new LockItem("BitLocker Encryption", DiagnosticSeverity.FAIL,
                    "CÓ Ổ ĐANG KHÓA BITLOCKER", "Yêu cầu người bán mở khóa và tắt BitLocker trước khi nhận máy.");
        }
        if (protectionOn) {
            return new LockItem("BitLocker Encryption", DiagnosticSeverity.WARN,
                    "Đang bật BitLocker (Protection On)", "Yêu cầu người bán cung cấp Recovery Key hoặc tắt BitLocker trước khi bàn giao.");
        }
        return new LockItem("BitLocker Encryption", DiagnosticSeverity.PASS,
                "Đã tắt (Protection Off)", "Không có ổ đĩa nào bị khóa mã hóa BitLocker.");
    }

    private LockItem checkVendorBiosPassword(String manufacturer) {
        if (!ToolLocator.isWindows()) {
            return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.UNKNOWN,
                    "Kiểm tra thủ công", "Chỉ hỗ trợ đọc WMI trên Windows.");
        }
        String m = manufacturer == null ? "" : manufacturer.toUpperCase(Locale.ROOT);
        if (m.contains("DELL")) {
            String ps = "Get-CimInstance -Namespace root\\dcim\\sysman -ClassName DCIM_BIOSPassword -ErrorAction SilentlyContinue | Select-Object AttributeName,IsSet | ConvertTo-Json -Compress";
            ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(5));
            if (res.isSuccess() && !res.stdout().isBlank()) {
                if (res.stdout().toLowerCase(Locale.ROOT).contains("\"isset\":true")) {
                    return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.FAIL,
                            "CÓ KHÓA BIOS (Dell WMI)", "Phát hiện Admin/System Password đang bật trong BIOS Dell! Yêu cầu mở khóa trước khi mua.");
                }
                return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.PASS,
                        "Không đặt mật khẩu BIOS (Dell WMI)", "DCIM_BIOSPassword báo IsSet = false.");
            }
        } else if (m.contains("LENOVO")) {
            String ps = "Get-CimInstance -Namespace root\\wmi -ClassName Lenovo_BiosPasswordSettings -ErrorAction SilentlyContinue | Select-Object PasswordState | ConvertTo-Json -Compress";
            ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(5));
            if (res.isSuccess() && !res.stdout().isBlank()) {
                try {
                    JsonNode n = MAPPER.readTree(res.stdout());
                    int state = n.path("PasswordState").asInt(-1);
                    if (state > 0) {
                        return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.FAIL,
                                "CÓ KHÓA BIOS (Lenovo WMI)", "Lenovo_BiosPasswordSettings.PasswordState = " + state + " — có mật khẩu BIOS/Supervisor đang bật!");
                    }
                    if (state == 0) {
                        return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.PASS,
                                "Không đặt mật khẩu BIOS (Lenovo WMI)", "PasswordState = 0.");
                    }
                } catch (Exception ignored) {
                }
            }
        } else if (m.contains("HP") || m.contains("HEWLETT")) {
            String ps = "Get-CimInstance -Namespace root\\HP\\InstrumentedBIOS -ClassName HP_BIOSSetting -ErrorAction SilentlyContinue | Where-Object { $_.Name -match 'Administrator Password|Setup Password' } | Select-Object Name,IsSet,Value | ConvertTo-Json -Compress";
            ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(5));
            if (res.isSuccess() && !res.stdout().isBlank()) {
                String lower = res.stdout().toLowerCase(Locale.ROOT);
                if (lower.contains("\"isset\":true") || lower.contains("enable")) {
                    return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.FAIL,
                            "CÓ KHÓA BIOS (HP WMI)", "Phát hiện mật khẩu Administrator/Setup Password đang bật trong BIOS HP!");
                }
                return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.PASS,
                        "Không đặt mật khẩu BIOS (HP WMI)", "HP_BIOSSetting không phát hiện mật khẩu Admin BIOS.");
            }
        }

        return new LockItem("BIOS / UEFI Password", DiagnosticSeverity.UNKNOWN,
                "Cần kiểm tra thủ công trong BIOS",
                "Hãng/Mainboard này không lộ trạng thái mật khẩu BIOS qua Windows WMI. Hãy khởi động lại nhấn F2/F10/F12/Del vào BIOS kiểm tra mục Security.");
    }
}
