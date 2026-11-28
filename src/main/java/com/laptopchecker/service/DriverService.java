package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.DriverModels.CatalogDriverCandidate;
import com.laptopchecker.model.DriverModels.DriverDeviceItem;
import com.laptopchecker.model.DriverModels.DriverInstallResult;
import com.laptopchecker.model.DriverModels.DriverIssueType;
import com.laptopchecker.model.SystemOverview;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DriverService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern VENDOR_PATTERN = Pattern.compile("(?:VEN|VID)_([0-9A-F]{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern DEVICE_PATTERN = Pattern.compile("(?:DEV|PID)_([0-9A-F]{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORT_HWID_PATTERN = Pattern.compile("((?:PCI|USB|HDAUDIO|ACPI)\\\\(?:VEN|VID)_[0-9A-F]{4}&(?:DEV|PID)_[0-9A-F]{4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern CATALOG_ROW_PATTERN = Pattern.compile(
            "<tr\\s+id=\"([a-f0-9-]{36})_R\\d+\"[^>]*>(.*?)</tr>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DOWNLOAD_URL_PATTERN = Pattern.compile(
            "https?://[^\\s\"'<>]+\\.(?:cab|exe|msi)",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> VENDOR_NAMES = Map.ofEntries(
            Map.entry("8086", "Intel"),
            Map.entry("10DE", "NVIDIA"),
            Map.entry("1002", "AMD / ATI"),
            Map.entry("1022", "AMD"),
            Map.entry("10EC", "Realtek"),
            Map.entry("0BDA", "Realtek USB"),
            Map.entry("14C3", "MediaTek"),
            Map.entry("17CB", "Qualcomm"),
            Map.entry("168C", "Qualcomm Atheros"),
            Map.entry("14E4", "Broadcom"),
            Map.entry("04F3", "ELAN Touchpad/HID"),
            Map.entry("06CB", "Synaptics Touchpad"),
            Map.entry("04F2", "Chicony Webcam"),
            Map.entry("13D3", "IMC Networks (Camera/Wi-Fi)"),
            Map.entry("5986", "Bison Webcam"),
            Map.entry("0C45", "Sonix/Microdia Camera"),
            Map.entry("046D", "Logitech"),
            Map.entry("1B21", "ASMedia USB/SATA"),
            Map.entry("1912", "Renesas USB"),
            Map.entry("144D", "Samsung NVMe"),
            Map.entry("2646", "Kingston SSD"),
            Map.entry("15B7", "WD / SanDisk NVMe"),
            Map.entry("1C5C", "SK Hynix NVMe")
    );

    public List<DriverDeviceItem> scanAllDrivers() {
        if (!ToolLocator.isWindows()) {
            return List.of();
        }
        String ps = """
                $drivers = @{}
                Get-CimInstance Win32_PnPSignedDriver -ErrorAction SilentlyContinue | ForEach-Object {
                  if ($_.DeviceID) { $drivers[$_.DeviceID] = $_ }
                }
                Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue | Where-Object { $_.Present -ne $false } | ForEach-Object {
                  $d = $drivers[$_.DeviceID]
                  [PSCustomObject]@{
                    Name = [string]$_.Name
                    PNPClass = [string]$_.PNPClass
                    DeviceID = [string]$_.DeviceID
                    HardwareID = @($_.HardwareID)
                    ErrorCode = [int]$_.ConfigManagerErrorCode
                    Provider = if ($d) { [string]$d.DriverProviderName } else { '' }
                    Version = if ($d) { [string]$d.DriverVersion } else { '' }
                    DriverDate = if ($d -and $d.DriverDate) { $d.DriverDate.ToString('yyyy-MM-dd') } else { '' }
                    InfName = if ($d) { [string]$d.InfName } else { '' }
                  }
                } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(15));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        return parsePnPEntitiesJson(res.stdout());
    }

    public static List<DriverDeviceItem> parsePnPEntitiesJson(String json) {
        List<DriverDeviceItem> items = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                addParsedDevice(root, items);
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    addParsedDevice(n, items);
                }
            }
        } catch (Exception ignored) {
        }

        items.sort(Comparator
                .comparingInt((DriverDeviceItem d) -> severityRank(d.severity()))
                .thenComparing(DriverDeviceItem::name, String.CASE_INSENSITIVE_ORDER));
        return items;
    }

    private static void addParsedDevice(JsonNode n, List<DriverDeviceItem> out) {
        String name = n.path("Name").asText("").trim();
        String deviceId = n.path("DeviceID").asText("").trim();
        if (name.isBlank() && deviceId.isBlank()) {
            return;
        }
        // Skip pseudo root/software enumerators that clutter the device list when healthy.
        int errCode = n.path("ErrorCode").asInt(0);
        if (errCode == 0 && (deviceId.startsWith("SWD\\") || deviceId.startsWith("ROOT\\"))) {
            return;
        }

        List<String> hwIds = new ArrayList<>();
        JsonNode hwNode = n.path("HardwareID");
        if (hwNode.isArray()) {
            for (JsonNode h : hwNode) {
                String s = h.asText("").trim();
                if (!s.isBlank()) hwIds.add(s);
            }
        } else if (hwNode.isTextual() && !hwNode.asText().isBlank()) {
            hwIds.add(hwNode.asText().trim());
        }

        String pnpClass = n.path("PNPClass").asText("").trim();
        String provider = n.path("Provider").asText("").trim();
        String version = n.path("Version").asText("").trim();
        String date = n.path("DriverDate").asText("").trim();
        String infName = n.path("InfName").asText("").trim();

        String primaryHw = hwIds.isEmpty() ? deviceId : hwIds.get(0);
        String decodedVendor = decodeVendorChip(primaryHw, deviceId);

        Classification cls = classifyDevice(name, pnpClass, primaryHw, errCode, provider, version, infName);
        out.add(new DriverDeviceItem(
                name.isBlank() ? "Unknown Device" : name,
                pnpClass,
                deviceId,
                hwIds,
                decodedVendor,
                errCode,
                provider,
                version,
                date,
                infName,
                cls.issueType(),
                cls.severity(),
                cls.detail()
        ));
    }

    private record Classification(DriverIssueType issueType, DiagnosticSeverity severity, String detail) {
    }

    private static Classification classifyDevice(
            String name,
            String pnpClass,
            String hwId,
            int errCode,
            String provider,
            String version,
            String infName
    ) {
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerClass = pnpClass.toLowerCase(Locale.ROOT);
        String lowerInf = infName.toLowerCase(Locale.ROOT);
        String lowerProv = provider.toLowerCase(Locale.ROOT);
        String upperHw = hwId.toUpperCase(Locale.ROOT);

        if (errCode == 28) {
            return new Classification(DriverIssueType.MISSING_DRIVER, DiagnosticSeverity.FAIL,
                    "Code 28: Thiết bị chưa được cài driver.");
        }
        if (errCode == 43) {
            String extra = lowerClass.contains("display")
                    ? " Lưu ý: Code 43 trên GPU thường báo hiệu lỗi phần cứng/VRAM hoặc driver xung đột nặng!"
                    : " Thiết bị báo lỗi phần cứng hoặc driver không phản hồi.";
            return new Classification(DriverIssueType.BROKEN_DRIVER, DiagnosticSeverity.FAIL,
                    "Code 43: Windows đã ngừng thiết bị vì báo lỗi." + extra);
        }
        if (errCode == 52) {
            return new Classification(DriverIssueType.BROKEN_DRIVER, DiagnosticSeverity.FAIL,
                    "Code 52: Driver không có chữ ký số hợp lệ (Unsigned driver).");
        }
        if (errCode == 22) {
            return new Classification(DriverIssueType.BROKEN_DRIVER, DiagnosticSeverity.WARN,
                    "Code 22: Thiết bị đang bị tắt (Disabled) trong Device Manager.");
        }
        if (errCode != 0) {
            return new Classification(DriverIssueType.BROKEN_DRIVER, DiagnosticSeverity.FAIL,
                    explainErrorCode(errCode));
        }

        // Detect generic Microsoft drivers installed instead of proper GPU/Audio/Touchpad drivers.
        if (lowerName.contains("microsoft basic display adapter")) {
            return new Classification(DriverIssueType.GENERIC_OR_WRONG_DRIVER, DiagnosticSeverity.FAIL,
                    "Đang chạy Microsoft Basic Display Adapter — thiếu driver đồ họa NVIDIA/AMD/Intel! Hiệu năng 3D, độ sáng và xuất màn hình ngoài bị khóa.");
        }
        if (lowerClass.contains("mouse") && lowerName.contains("ps/2 compatible mouse")
                && (upperHw.contains("VEN_") || upperHw.contains("ACPI\\"))) {
            return new Classification(DriverIssueType.GENERIC_OR_WRONG_DRIVER, DiagnosticSeverity.WARN,
                    "Chuột/Touchpad đang chạy driver PS/2 cơ bản — có thể thiếu driver I2C HID / Precision Touchpad của hãng.");
        }
        if (lowerClass.contains("media") && lowerName.equals("high definition audio device")
                && lowerProv.contains("microsoft")
                && (upperHw.contains("VEN_10EC") || upperHw.contains("VEN_14F1"))) {
            return new Classification(DriverIssueType.GENERIC_OR_WRONG_DRIVER, DiagnosticSeverity.WARN,
                    "Đang dùng driver âm thanh mặc định Microsoft cho chip Realtek/Conexant — nên cài driver hãng để nhận đủ mic combo/lọc nhiễu.");
        }
        if (version.isBlank() && (lowerName.contains("unknown") || lowerName.contains("sm bus")
                || lowerName.contains("pci ") || lowerName.contains("base system device")
                || lowerName.contains("video controller") || lowerName.contains("network controller"))) {
            return new Classification(DriverIssueType.MISSING_DRIVER, DiagnosticSeverity.FAIL,
                    "Thiết bị hệ thống/PCI chưa gắn driver hoàn chỉnh (thiếu Chipset/ME/Driver hãng).");
        }
        if ("oem".equals(lowerInf) && version.isBlank()) {
            return new Classification(DriverIssueType.MISSING_DRIVER, DiagnosticSeverity.WARN,
                    "Không có thông tin phiên bản driver.");
        }

        return new Classification(DriverIssueType.OK, DiagnosticSeverity.PASS,
                "Driver hoạt động bình thường.");
    }

    private static String explainErrorCode(int code) {
        return switch (code) {
            case 1 -> "Code 1: Thiết bị cấu hình sai hoặc thiếu driver chuẩn.";
            case 10 -> "Code 10: Không thể khởi động thiết bị (lỗi driver hoặc phần cứng không phản hồi).";
            case 12 -> "Code 12: Xung đột tài nguyên hệ thống (IRQ/DMA/Memory).";
            case 18 -> "Code 18: Cần cài lại driver cho thiết bị này.";
            case 19 -> "Code 19: Registry cấu hình driver bị lỗi.";
            case 31 -> "Code 31: Thiết bị hoạt động không đúng do Windows không nạp được driver.";
            case 37 -> "Code 37: Windows không khởi tạo được driver của thiết bị.";
            case 39 -> "Code 39: File driver bị hỏng hoặc thiếu tệp hệ thống.";
            case 45 -> "Code 45: Thiết bị hiện không kết nối vào máy.";
            default -> "Code " + code + ": Device Manager báo lỗi driver/thiết bị.";
        };
    }

    public static String decodeVendorChip(String primaryHwId, String fallbackId) {
        String source = (primaryHwId == null || primaryHwId.isBlank()) ? (fallbackId == null ? "" : fallbackId) : primaryHwId;
        String ven = extractGroup(VENDOR_PATTERN, source);
        String dev = extractGroup(DEVICE_PATTERN, source);
        if (ven == null) {
            return source.startsWith("ACPI\\") ? "ACPI Platform Device" : "Không rõ mã PCI/USB";
        }
        String vendorName = VENDOR_NAMES.getOrDefault(ven.toUpperCase(Locale.ROOT), "Vendor " + ven.toUpperCase(Locale.ROOT));
        return dev != null
                ? vendorName + " (VEN:" + ven.toUpperCase(Locale.ROOT) + " DEV:" + dev.toUpperCase(Locale.ROOT) + ")"
                : vendorName + " (" + ven.toUpperCase(Locale.ROOT) + ")";
    }

    private static String extractGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    public DriverInstallResult rescanWindowsHardware() {
        if (!ToolLocator.isWindows()) {
            return new DriverInstallResult(false, false, "Chỉ hỗ trợ trên Windows.", "");
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(List.of("pnputil.exe", "/scan-devices"), Duration.ofSeconds(15));
        return new DriverInstallResult(res.isSuccess(), false,
                res.isSuccess() ? "Đã quét lại Plug & Play phần cứng." : "Quét phần cứng thất bại: " + res.stderr(),
                res.stdout() + "\n" + res.stderr());
    }

    public DriverInstallResult searchAndInstallViaWindowsUpdate(boolean installDrivers) {
        if (!ToolLocator.isWindows()) {
            return new DriverInstallResult(false, false, "Windows Update API chỉ chạy trên Windows.", "");
        }
        String ps = """
                try {
                  $session = New-Object -ComObject Microsoft.Update.Session
                  $searcher = $session.CreateUpdateSearcher()
                  $result = $searcher.Search("IsInstalled=0 and Type='Driver'")
                  if ($result.Updates.Count -eq 0) {
                    @{ success=$true; found=0; reboot=$false; message='Windows Update không tìm thấy gói driver nào mới.' } | ConvertTo-Json -Compress
                    exit 0
                  }
                  $titles = @()
                  foreach ($u in $result.Updates) { $titles += $u.Title }
                  if (-not __DO_INSTALL__) {
                    @{ success=$true; found=$result.Updates.Count; reboot=$false; message=('Tìm thấy ' + $result.Updates.Count + ' driver trên Windows Update: ' + ($titles -join '; ')) } | ConvertTo-Json -Compress
                    exit 0
                  }
                  $downloader = $session.CreateUpdateDownloader()
                  $downloader.Updates = $result.Updates
                  $dlRes = $downloader.Download()
                  $installer = $session.CreateUpdateInstaller()
                  $installer.Updates = $result.Updates
                  $inRes = $installer.Install()
                  @{
                    success = ($inRes.ResultCode -eq 2 -or $inRes.ResultCode -eq 3)
                    found = $result.Updates.Count
                    reboot = [bool]$inRes.RebootRequired
                    message = ('Đã xử lý ' + $result.Updates.Count + ' driver từ Windows Update (ResultCode=' + $inRes.ResultCode + '): ' + ($titles -join '; '))
                  } | ConvertTo-Json -Compress
                } catch {
                  @{ success=$false; found=0; reboot=$false; message=('Lỗi Windows Update API: ' + $_.Exception.Message) } | ConvertTo-Json -Compress
                }
                """.replace("__DO_INSTALL__", installDrivers ? "$true" : "$false");

        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofMinutes(4));
        if (res.timedOut()) {
            return new DriverInstallResult(false, false, "Windows Update mất quá nhiều thời gian (quá 4 phút).", res.stdout());
        }
        try {
            JsonNode n = MAPPER.readTree(res.stdout());
            return new DriverInstallResult(
                    n.path("success").asBoolean(false),
                    n.path("reboot").asBoolean(false),
                    n.path("message").asText(res.stdout()),
                    res.stdout() + "\n" + res.stderr()
            );
        } catch (Exception ex) {
            return new DriverInstallResult(false, false,
                    "Không gọi được Windows Update: " + (res.stderr().isBlank() ? res.stdout() : res.stderr()),
                    res.stdout() + "\n" + res.stderr());
        }
    }

    public List<CatalogDriverCandidate> searchMicrosoftCatalog(DriverDeviceItem device) throws IOException, InterruptedException {
        List<String> queries = buildCatalogSearchQueries(device);
        for (String q : queries) {
            List<CatalogDriverCandidate> found = fetchCatalogResults(q);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    public static List<String> buildCatalogSearchQueries(DriverDeviceItem device) {
        List<String> queries = new ArrayList<>();
        if (device == null) {
            return queries;
        }
        if (device.hardwareIds() != null) {
            for (String hw : device.hardwareIds()) {
                if (!hw.isBlank() && !queries.contains(hw)) {
                    queries.add(hw);
                }
                Matcher m = SHORT_HWID_PATTERN.matcher(hw);
                if (m.find()) {
                    String shortId = m.group(1);
                    if (!queries.contains(shortId)) {
                        queries.add(shortId);
                    }
                }
            }
        }
        if (device.deviceId() != null && !device.deviceId().isBlank()) {
            Matcher m = SHORT_HWID_PATTERN.matcher(device.deviceId());
            if (m.find() && !queries.contains(m.group(1))) {
                queries.add(m.group(1));
            }
        }
        if (queries.isEmpty() && device.name() != null && !device.name().isBlank()) {
            queries.add(device.name());
        }
        return queries;
    }

    private List<CatalogDriverCandidate> fetchCatalogResults(String query) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        String url = "https://www.catalog.update.microsoft.com/Search.aspx?q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .GET()
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200 || resp.body() == null) {
            return List.of();
        }
        return parseCatalogSearchHtml(resp.body());
    }

    public static List<CatalogDriverCandidate> parseCatalogSearchHtml(String html) {
        List<CatalogDriverCandidate> list = new ArrayList<>();
        if (html == null || html.isBlank()) {
            return list;
        }
        Matcher rowMatcher = CATALOG_ROW_PATTERN.matcher(html);
        while (rowMatcher.find()) {
            String uid = rowMatcher.group(1);
            String rowHtml = rowMatcher.group(2);
            String title = extractCellText(rowHtml, uid + "_C1_R\\d+");
            String products = extractCellText(rowHtml, uid + "_C2_R\\d+");
            String classification = extractCellText(rowHtml, uid + "_C3_R\\d+");
            String updated = extractCellText(rowHtml, uid + "_C4_R\\d+");
            String version = extractCellText(rowHtml, uid + "_C5_R\\d+");
            String sizeText = extractSpanText(rowHtml, uid + "_size");
            long sizeBytes = 0L;
            try {
                String orig = extractSpanText(rowHtml, uid + "_originalSize");
                if (!orig.isBlank()) sizeBytes = Long.parseLong(orig);
            } catch (NumberFormatException ignored) {
            }

            if (!title.isBlank()) {
                list.add(new CatalogDriverCandidate(uid, title, products, classification, updated, version, sizeText, sizeBytes));
            }
        }

        // Prioritize Windows 11/10 driver packages first.
        list.sort((a, b) -> Integer.compare(scoreCatalogCandidate(b), scoreCatalogCandidate(a)));
        return list;
    }

    private static int scoreCatalogCandidate(CatalogDriverCandidate c) {
        String p = (c.products() + " " + c.title()).toLowerCase(Locale.ROOT);
        int score = 0;
        if (p.contains("windows 11")) score += 30;
        if (p.contains("windows 10")) score += 20;
        if (p.contains("64") || p.contains("x64") || p.contains("amd64")) score += 10;
        if (p.contains("arm64")) score -= 40;
        return score;
    }

    private static String extractCellText(String rowHtml, String idRegex) {
        Pattern p = Pattern.compile("<td[^>]*id=\"" + idRegex + "\"[^>]*>(.*?)</td>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher m = p.matcher(rowHtml);
        if (!m.find()) {
            return "";
        }
        return cleanHtml(m.group(1));
    }

    private static String extractSpanText(String rowHtml, String idExact) {
        Pattern p = Pattern.compile("<span[^>]*id=\"" + Pattern.quote(idExact) + "\"[^>]*>(.*?)</span>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher m = p.matcher(rowHtml);
        if (!m.find()) {
            return "";
        }
        return cleanHtml(m.group(1));
    }

    private static String cleanHtml(String raw) {
        return raw.replaceAll("<[^>]+>", " ")
                .replace("&amp;", "&")
                .replace("&nbsp;", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    public static List<String> parseCatalogDownloadUrls(String dialogHtml) {
        List<String> urls = new ArrayList<>();
        if (dialogHtml == null) {
            return urls;
        }
        Matcher m = DOWNLOAD_URL_PATTERN.matcher(dialogHtml);
        while (m.find()) {
            String u = m.group().replace("\\/", "/");
            if (!urls.contains(u)) {
                urls.add(u);
            }
        }
        return urls;
    }

    public DriverInstallResult installFromMicrosoftCatalog(
            CatalogDriverCandidate candidate,
            Consumer<String> progressLog
    ) {
        if (!ToolLocator.isWindows()) {
            return new DriverInstallResult(false, false, "Chỉ cài đặt driver được trên Windows.", "");
        }
        Path tempRoot = null;
        try {
            progressLog.accept("Đang lấy link tải gói .cab chính chủ Microsoft cho: " + candidate.title() + "...");
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

            String payload = "[{\"size\":0,\"languages\":\"\",\"uidInfo\":\"" + candidate.updateId()
                    + "\",\"updateID\":\"" + candidate.updateId() + "\"}]";
            String form = "updateIDs=" + URLEncoder.encode(payload, StandardCharsets.UTF_8);

            HttpRequest dialogReq = HttpRequest.newBuilder(URI.create("https://www.catalog.update.microsoft.com/DownloadDialog.aspx"))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();

            HttpResponse<String> dialogResp = client.send(dialogReq, HttpResponse.BodyHandlers.ofString());
            List<String> urls = parseCatalogDownloadUrls(dialogResp.body());
            if (urls.isEmpty()) {
                return new DriverInstallResult(false, false,
                        "Không lấy được link tải .cab từ Microsoft Update Catalog.", dialogResp.body());
            }

            tempRoot = Files.createTempDirectory("lc_driver_cab_");
            Path extractDir = tempRoot.resolve("extracted");
            Files.createDirectories(extractDir);

            String dlUrl = urls.get(0);
            String fileName = dlUrl.substring(dlUrl.lastIndexOf('/') + 1);
            if (fileName.isBlank()) fileName = "driver.cab";
            Path downloadedFile = tempRoot.resolve(fileName);

            progressLog.accept("Đang tải gói driver (" + candidate.sizeText() + "): " + dlUrl);
            HttpRequest fileReq = HttpRequest.newBuilder(URI.create(dlUrl))
                    .timeout(Duration.ofMinutes(4))
                    .header("User-Agent", "Mozilla/5.0")
                    .GET()
                    .build();
            HttpResponse<InputStream> fileResp = client.send(fileReq, HttpResponse.BodyHandlers.ofInputStream());
            if (fileResp.statusCode() != 200) {
                return new DriverInstallResult(false, false,
                        "Tải gói driver thất bại (HTTP " + fileResp.statusCode() + ").", "");
            }
            try (InputStream in = fileResp.body()) {
                Files.copy(in, downloadedFile, StandardCopyOption.REPLACE_EXISTING);
            }

            if (fileName.toLowerCase(Locale.ROOT).endsWith(".cab")) {
                progressLog.accept("Đang giải nén file .cab...");
                ProcessRunner.CommandResult expRes = ProcessRunner.run(
                        List.of("expand.exe", downloadedFile.toString(), "-F:*", extractDir.toString()),
                        Duration.ofMinutes(2)
                );
                if (!expRes.isSuccess()) {
                    return new DriverInstallResult(false, false,
                            "Giải nén .cab thất bại: " + expRes.stderr(), expRes.stdout() + "\n" + expRes.stderr());
                }
                progressLog.accept("Đang cài đặt driver (.inf) qua pnputil...");
                return installFromLocalFolder(extractDir);
            } else {
                return new DriverInstallResult(false, false,
                        "Gói tải về là file " + fileName + " (không phải .cab tự động). Hãy cài thủ công.", dlUrl);
            }
        } catch (Exception ex) {
            return new DriverInstallResult(false, false, "Lỗi cài đặt từ Microsoft Catalog: " + ex.getMessage(), "");
        } finally {
            deleteDirectoryQuietly(tempRoot);
        }
    }

    public DriverInstallResult installFromLocalFolder(Path folderOrInf) {
        if (!ToolLocator.isWindows()) {
            return new DriverInstallResult(false, false, "pnputil.exe chỉ chạy trên Windows.", "");
        }
        if (folderOrInf == null || !Files.exists(folderOrInf)) {
            return new DriverInstallResult(false, false, "Đường dẫn driver không tồn tại.", "");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("pnputil.exe");
        cmd.add("/add-driver");
        if (Files.isDirectory(folderOrInf)) {
            cmd.add(folderOrInf.toAbsolutePath().resolve("*.inf").toString());
            cmd.add("/subdirs");
        } else {
            cmd.add(folderOrInf.toAbsolutePath().toString());
        }
        cmd.add("/install");

        ProcessRunner.CommandResult res = ProcessRunner.run(cmd, Duration.ofMinutes(3));
        String combined = (res.stdout() + "\n" + res.stderr()).trim();
        // pnputil exit code 3010 means success with reboot required; 259 means no newer/matching device found.
        if (res.exitCode() == 0) {
            return new DriverInstallResult(true, false, "Cài đặt driver thành công!", combined);
        }
        if (res.exitCode() == 3010) {
            return new DriverInstallResult(true, true, "Cài đặt driver thành công (Cần khởi động lại máy để áp dụng).", combined);
        }
        if (res.exitCode() == 259) {
            return new DriverInstallResult(false, false,
                    "Không tìm thấy thiết bị nào phù hợp hoặc máy đang có driver mới hơn (Exit 259).", combined);
        }
        return new DriverInstallResult(false, false,
                "Cài driver không thành công (Exit code " + res.exitCode() + "). Kiểm tra quyền Administrator.", combined);
    }

    public static String buildVendorDriverUrl(DriverDeviceItem item, SystemOverview overview) {
        String hw = item != null ? item.primaryHardwareId().toUpperCase(Locale.ROOT) : "";
        String name = item != null ? item.name().toUpperCase(Locale.ROOT) : "";

        if (hw.contains("VEN_10DE") || name.contains("NVIDIA")) {
            return "https://www.nvidia.com/Download/index.aspx";
        }
        if (hw.contains("VEN_1002") || name.contains("AMD") || name.contains("RADEON")) {
            return "https://www.amd.com/en/support/download/drivers.html";
        }
        if (hw.contains("VEN_8086") || name.contains("INTEL")) {
            return "https://www.intel.com/content/www/us/en/download-center/home.html";
        }
        if (overview != null && overview.manufacturer() != null && !overview.manufacturer().isBlank()) {
            String oem = overview.manufacturer().toUpperCase(Locale.ROOT);
            String serial = overview.serialNumber() == null ? "" : URLEncoder.encode(overview.serialNumber(), StandardCharsets.UTF_8);
            if (oem.contains("DELL")) {
                return "https://www.dell.com/support/home/en-us/product-support/servicetag/" + serial + "/drivers";
            }
            if (oem.contains("LENOVO")) {
                return "https://pcsupport.lenovo.com/products/" + serial + "/downloads/driver-list";
            }
            if (oem.contains("HP") || oem.contains("HEWLETT")) {
                return "https://support.hp.com/us-en/drivers";
            }
            if (oem.contains("ASUS")) {
                return "https://www.asus.com/support/download-center/";
            }
            if (oem.contains("ACER")) {
                return "https://www.acer.com/us-en/support/drivers-and-manuals";
            }
            if (oem.contains("MSI")) {
                return "https://www.msi.com/support/download";
            }
        }
        return "https://www.catalog.update.microsoft.com/Search.aspx?q="
                + URLEncoder.encode(item != null ? item.primaryHardwareId() : "", StandardCharsets.UTF_8);
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static int severityRank(DiagnosticSeverity sev) {
        return switch (sev) {
            case FAIL -> 0;
            case WARN -> 1;
            case UNKNOWN -> 2;
            case INFO -> 3;
            case PASS -> 4;
        };
    }
}
