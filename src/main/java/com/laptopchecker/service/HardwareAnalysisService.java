package com.laptopchecker.service;

import com.laptopchecker.db.SpecDatabase;
import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.Finding;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.RamModuleInfo;
import com.laptopchecker.model.StorageDriveInfo;
import com.laptopchecker.model.StressModels;
import com.laptopchecker.model.SystemOverview;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class HardwareAnalysisService {
    private static final Pattern PCIE_WIDTH_PATTERN = Pattern.compile("x(\\d+)", Pattern.CASE_INSENSITIVE);
    private final SpecDatabase db;

    public HardwareAnalysisService() {
        this(SpecDatabase.getInstance());
    }

    public HardwareAnalysisService(SpecDatabase db) {
        this.db = db;
    }

    public List<Finding> analyzeGpuFakeAndSpecs(List<GpuInfo> gpus, boolean isLaptop) {
        List<Finding> findings = new ArrayList<>();
        if (gpus == null || gpus.isEmpty()) {
            findings.add(new Finding(DiagnosticSeverity.WARN, "GPU",
                    "Không phát hiện card đồ họa", "Không đọc được thông tin adapter GPU."));
            return findings;
        }

        for (GpuInfo gpu : gpus) {
            Optional<SpecDatabase.GpuSpecEntry> byPci = db.findGpuByPciId(gpu.vendorId(), gpu.deviceId());
            Optional<SpecDatabase.GpuSpecEntry> byName = db.findGpuByReportedName(gpu.name(), isLaptop);

            if (byPci.isPresent() && byName.isPresent()) {
                SpecDatabase.GpuSpecEntry realSpec = byPci.get();
                SpecDatabase.GpuSpecEntry claimedSpec = byName.get();
                if (!realSpec.id().equals(claimedSpec.id())) {
                    // Check if claimed GPU belongs to a completely different model while PCI ID matches an older donor card.
                    findings.add(new Finding(
                            DiagnosticSeverity.FAIL,
                            "GPU Fake Check",
                            "NGHI VẤN CARD ĐỒ HỌA FAKE: " + gpu.name(),
                            String.format("Tên hiển thị là '%s' nhưng PCI Device ID (%s) thực tế thuộc về '%s'! Dấu hiệu bị flash lại VBIOS.",
                                    gpu.name(), gpu.pciIdFormatted(), realSpec.canonicalName())
                    ));
                    continue;
                }
            }

            if (byPci.isPresent()) {
                SpecDatabase.GpuSpecEntry spec = byPci.get();
                boolean vramMatches = spec.vramMbOptions() == null || spec.vramMbOptions().isEmpty()
                        || gpu.dedicatedVramMb() <= 0
                        || spec.vramMbOptions().stream().anyMatch(opt -> Math.abs(opt - gpu.dedicatedVramMb()) <= 256);
                if (!vramMatches) {
                    findings.add(new Finding(
                            DiagnosticSeverity.FAIL,
                            "GPU Fake Check",
                            "Sai lệch dung lượng VRAM trên " + gpu.name(),
                            String.format("PCI ID %s (%s) chuẩn chỉ có VRAM %s MB nhưng hệ thống đang báo %d MB.",
                                    gpu.pciIdFormatted(), spec.canonicalName(), spec.vramMbOptions(), gpu.dedicatedVramMb())
                    ));
                } else {
                    String donorNote = spec.commonFakeDonor()
                            ? " (Lưu ý: dòng chip cũ này hay bị dùng để mod VBIOS thành card đời cao, đã xác thực đúng tên & PCI ID)."
                            : "";
                    findings.add(new Finding(
                            DiagnosticSeverity.PASS,
                            "GPU Check",
                            "Xác thực GPU hợp lệ: " + gpu.name(),
                            String.format("PCI ID %s khớp chuẩn %s, VRAM %d MB.%s",
                                    gpu.pciIdFormatted(), spec.canonicalName(), gpu.dedicatedVramMb(), donorNote)
                    ));
                }
            } else if (gpu.discreteGpu()) {
                findings.add(new Finding(
                        DiagnosticSeverity.INFO,
                        "GPU Check",
                        gpu.name() + " (Chưa có trong DB nội bộ)",
                        String.format("PCI ID: %s | VRAM: %d MB | Driver: %s",
                                gpu.pciIdFormatted(), gpu.dedicatedVramMb(),
                                gpu.driverVersion().isBlank() ? "N/A" : gpu.driverVersion())
                ));
            }
        }
        return findings;
    }

    public List<Finding> analyzeSystemCompatibilityAndBaseline(
            SystemOverview overview,
            CpuInfo cpu,
            List<RamModuleInfo> ramModules,
            List<GpuInfo> gpus,
            List<StorageDriveInfo> drives,
            BatteryInfo battery
    ) {
        List<Finding> findings = new ArrayList<>();

        analyzeRam(ramModules, cpu, findings);
        analyzeCpuGpuBalanceAndPcie(cpu, gpus, findings);
        analyzePsuRequirement(overview, cpu, gpus, findings);

        if (overview != null && overview.deviceType() == SystemOverview.DeviceType.LAPTOP) {
            analyzeLaptopModelBaseline(overview, cpu, ramModules, drives, battery, findings);
        }
        return findings;
    }

    private void analyzeRam(List<RamModuleInfo> modules, CpuInfo cpu, List<Finding> findings) {
        if (modules == null || modules.isEmpty()) {
            findings.add(new Finding(DiagnosticSeverity.WARN, "RAM",
                    "Không đọc được thanh RAM vật lý", "Kiểm tra lại thông tin khe cắm RAM."));
            return;
        }

        double totalGb = modules.stream().mapToDouble(RamModuleInfo::capacityGb).sum();
        if (modules.size() == 1) {
            findings.add(new Finding(
                    DiagnosticSeverity.WARN,
                    "Tương thích RAM",
                    String.format(Locale.ROOT, "Đang chạy Single-Channel (1 thanh %.0f GB)", totalGb),
                    "Chỉ có 1 thanh RAM nên băng thông giảm một nửa so với Dual-Channel (nên kiểm tra máy có khe trống nâng cấp hay RAM hàn chết)."
            ));
        } else {
            findings.add(new Finding(
                    DiagnosticSeverity.PASS,
                    "Tương thích RAM",
                    String.format(Locale.ROOT, "Đa kênh (%d thanh, tổng %.0f GB)", modules.size(), totalGb),
                    "Các khe RAM đang chạy cấu hình đa thanh."
            ));
        }

        Set<Long> capacities = new HashSet<>();
        Set<Integer> ratedSpeeds = new HashSet<>();
        for (RamModuleInfo m : modules) {
            capacities.add(m.capacityBytes());
            if (m.ratedSpeedMhz() > 0) {
                ratedSpeeds.add(m.ratedSpeedMhz());
            }
            if (m.ratedSpeedMhz() > 0 && m.configuredSpeedMhz() > 0
                    && m.configuredSpeedMhz() < m.ratedSpeedMhz() * 0.82) {
                findings.add(new Finding(
                        DiagnosticSeverity.WARN,
                        "RAM Speed",
                        String.format("RAM khe %s chạy thấp hơn xung định mức (%d vs %d MHz)",
                                m.slot(), m.configuredSpeedMhz(), m.ratedSpeedMhz()),
                        "Có thể BIOS chưa bật XMP/DOCP hoặc bị kéo tụt bus theo thanh RAM khác / giới hạn CPU."
                ));
            }
        }

        if (capacities.size() > 1 || ratedSpeeds.size() > 1) {
            findings.add(new Finding(
                    DiagnosticSeverity.WARN,
                    "RAM Lệch cặp",
                    "Các thanh RAM khác dung lượng hoặc khác tốc độ bus",
                    "Dấu hiệu máy đã từng nâng cấp/thay lẻ thanh RAM; kiểm tra kỹ tính ổn định khi chạy Dual-Channel."
            ));
        }

        if (cpu != null) {
            db.findCpuSpec(cpu.name()).ifPresent(cpuSpec -> {
                for (RamModuleInfo m : modules) {
                    if (m.configuredSpeedMhz() > 0 && m.configuredSpeedMhz() > cpuSpec.maxRamMhz() + 200) {
                        findings.add(new Finding(
                                DiagnosticSeverity.INFO,
                                "RAM vs CPU",
                                String.format("RAM chạy %d MHz (XMP/OC vượt mức JEDEC chuẩn %d MHz của %s)",
                                        m.configuredSpeedMhz(), cpuSpec.maxRamMhz(), cpuSpec.generation()),
                                "Nên chạy Stress Test CPU+RAM để đảm bảo XMP không gây màn hình xanh."
                        ));
                        break;
                    }
                }
            });
        }
    }

    private void analyzeCpuGpuBalanceAndPcie(CpuInfo cpu, List<GpuInfo> gpus, List<Finding> findings) {
        if (gpus == null || gpus.isEmpty()) {
            return;
        }
        int cpuTier = cpu != null ? db.findCpuSpec(cpu.name()).map(SpecDatabase.CpuSpecEntry::tier).orElse(0) : 0;

        for (GpuInfo gpu : gpus) {
            if (!gpu.discreteGpu()) {
                continue;
            }
            Optional<SpecDatabase.GpuSpecEntry> gpuSpecOpt = db.findGpuByPciId(gpu.vendorId(), gpu.deviceId())
                    .or(() -> db.findGpuByReportedName(gpu.name(), false));

            if (gpuSpecOpt.isPresent()) {
                SpecDatabase.GpuSpecEntry gs = gpuSpecOpt.get();
                if (cpuTier > 0) {
                    int diff = gs.tier() - cpuTier;
                    if (diff >= 3) {
                        findings.add(new Finding(
                                DiagnosticSeverity.WARN,
                                "Cân bằng CPU–GPU",
                                "Nghẽn cổ chai CPU (CPU yếu hơn GPU đáng kể)",
                                String.format("%s (Tier %d) đi cùng %s (Tier %d) — CPU có thể không khai thác hết hiệu năng GPU.",
                                        cpu.name(), cpuTier, gpu.name(), gs.tier())
                        ));
                    } else if (diff <= -4) {
                        findings.add(new Finding(
                                DiagnosticSeverity.INFO,
                                "Cân bằng CPU–GPU",
                                "GPU yếu hơn nhiều so với CPU",
                                String.format("%s (Tier %d) đi cùng %s (Tier %d).",
                                        cpu.name(), cpuTier, gpu.name(), gs.tier())
                        ));
                    } else {
                        findings.add(new Finding(
                                DiagnosticSeverity.PASS,
                                "Cân bằng CPU–GPU",
                                "Cặp CPU & GPU cân đối",
                                String.format("%s và %s tương xứng nhau về phân khúc hiệu năng.", cpu.name(), gpu.name())
                        ));
                    }
                }

                if (gpu.pcieLinkInfo() != null && !gpu.pcieLinkInfo().isBlank()) {
                    Matcher m = PCIE_WIDTH_PATTERN.matcher(gpu.pcieLinkInfo());
                    if (m.find()) {
                        int actualLanes = Integer.parseInt(m.group(1));
                        if (actualLanes < gs.pcieLanes() && actualLanes <= 4) {
                            findings.add(new Finding(
                                    DiagnosticSeverity.WARN,
                                    "Băng thông PCIe",
                                    String.format("GPU đang chạy PCIe x%d (chuẩn card là x%d)", actualLanes, gs.pcieLanes()),
                                    "Có thể card đang cắm nhầm khe PCIe dưới hoặc khe/chân tiếp xúc có vấn đề (lưu ý một số GPU tiết kiệm điện về x1 khi idle)."
                            ));
                        }
                    }
                }
            }
        }
    }

    private void analyzePsuRequirement(
            SystemOverview overview,
            CpuInfo cpu,
            List<GpuInfo> gpus,
            List<Finding> findings
    ) {
        int peakWatts = estimatePeakSystemWatts(cpu, gpus);
        int recommendedPsu = recommendPsuWattage(peakWatts);
        boolean isLaptop = overview != null && overview.deviceType() == SystemOverview.DeviceType.LAPTOP;

        if (!isLaptop) {
            findings.add(new Finding(
                    DiagnosticSeverity.INFO,
                    "Công suất Nguồn (PSU)",
                    String.format("Khuyến nghị PSU tối thiểu %dW (Tải đỉnh ước tính ~%dW)", recommendedPsu, peakWatts),
                    "Nguồn PC thông thường không truyền Watt qua phần mềm — hãy kiểm tra tem công suất thực (80 Plus) trên bộ nguồn và chạy Stress CPU+GPU để đo sụt áp +12V."
            ));
        }
    }

    private void analyzeLaptopModelBaseline(
            SystemOverview overview,
            CpuInfo cpu,
            List<RamModuleInfo> ramModules,
            List<StorageDriveInfo> drives,
            BatteryInfo battery,
            List<Finding> findings
    ) {
        Optional<SpecDatabase.LaptopSpecEntry> matchOpt = db.findLaptopSpec(
                overview.manufacturer(), overview.model(), overview.sku());
        if (matchOpt.isEmpty()) {
            findings.add(new Finding(
                    DiagnosticSeverity.INFO,
                    "Đối chiếu Model Laptop",
                    "Model '" + overview.model() + "' chưa có trong DB mẫu offline",
                    "BIOS/máy không tự lưu cấu hình xuất xưởng của hãng — App đã đọc cấu hình thực tế trên máy; hãy mở tab 7 (Giấy tờ & Khóa máy) để tra nhanh Serial/PSREF trên web chính hãng."
            ));
            return;
        }

        SpecDatabase.LaptopSpecEntry spec = matchOpt.get();
        findings.add(new Finding(
                DiagnosticSeverity.PASS,
                "Nhận diện Model Laptop",
                String.format("Khớp dòng máy: %s (ra mắt ~%d)", spec.modelName(), spec.releaseYear()),
                String.format("Chuẩn RAM: %s (%s GB) | Ổ gốc: %s GB | Pin gốc: %d–%d Wh",
                        spec.ramType(), spec.expectedRamGbOptions(), spec.expectedStorageGbOptions(),
                        spec.expectedBatteryWhMin(), spec.expectedBatteryWhMax())
        ));

        if (cpu != null && spec.expectedCpuHints() != null && !spec.expectedCpuHints().isEmpty()) {
            String cpuUpper = cpu.name().toUpperCase(Locale.ROOT);
            boolean cpuMatches = spec.expectedCpuHints().stream()
                    .anyMatch(h -> cpuUpper.contains(h.toUpperCase(Locale.ROOT)));
            if (!cpuMatches) {
                findings.add(new Finding(
                        DiagnosticSeverity.WARN,
                        "Đối chiếu CPU Laptop",
                        "CPU hiện tại (" + cpu.name() + ") khác với đời CPU phổ biến của " + spec.modelName(),
                        "Kiểm tra lại xem đây là phiên bản nâng cấp/biến thể khác hay mainboard đã bị thay thế."
                ));
            }
        }

        if (battery != null && battery.present() && battery.designCapacityMwh() > 0) {
            double wh = battery.designCapacityMwh() / 1000.0;
            if (wh < spec.expectedBatteryWhMin() - 5 || wh > spec.expectedBatteryWhMax() + 10) {
                findings.add(new Finding(
                        DiagnosticSeverity.WARN,
                        "Đối chiếu Pin Laptop",
                        String.format(Locale.ROOT, "Pin thiết kế %.1f Wh nằm ngoài dải chuẩn %d–%d Wh của %s",
                                wh, spec.expectedBatteryWhMin(), spec.expectedBatteryWhMax(), spec.modelName()),
                        "Có khả năng máy đã thay pin lô hoặc pin khác dung lượng gốc."
                ));
            }
        } else if (battery != null && battery.present() && battery.fullChargeCapacityMwh() > 0) {
            Optional<BatteryService.EstimatedWearRange> estOpt =
                    BatteryService.estimateWearRangeFromModel(battery, overview);
            if (estOpt.isPresent()) {
                BatteryService.EstimatedWearRange est = estOpt.get();
                double fullWh = battery.fullChargeCapacityMwh() / 1000.0;
                String cyclesStr = battery.cycleCount() >= 0 ? String.valueOf(battery.cycleCount()) : "chưa rõ";
                if (est.maxWearPct() >= 20.0) {
                    DiagnosticSeverity sev = est.minWearPct() >= 40.0 ? DiagnosticSeverity.FAIL : DiagnosticSeverity.WARN;
                    findings.add(new Finding(
                            sev,
                            "Ước tính Pin Laptop",
                            String.format(Locale.ROOT,
                                    "Mạch pin không báo Design Capacity — ước tính chai ~%.0f%%–%.0f%%",
                                    est.minWearPct(), est.maxWearPct()),
                            String.format(Locale.ROOT,
                                    "Dung lượng thực tế %.1f Wh so với pin gốc %s (%d–%d Wh), đã sạc %s lần. Thường gặp khi thay pin lô/OEM thiếu EEPROM hoặc mạch pin bị lỗi.",
                                    fullWh, est.modelName(), est.expectedWhMin(), est.expectedWhMax(), cyclesStr)
                    ));
                } else {
                    findings.add(new Finding(
                            DiagnosticSeverity.INFO,
                            "Ước tính Pin Laptop",
                            String.format(Locale.ROOT,
                                    "Mạch pin không báo Design Capacity (dung lượng thực %.1f Wh tương đương pin gốc %d–%d Wh)",
                                    fullWh, est.expectedWhMin(), est.expectedWhMax()),
                            String.format("Pin vẫn giữ mức dung lượng khá so với pin gốc %s; vẫn nên test rút sạc kiểm tra độ sụt %% thực tế.", est.modelName())
                    ));
                }
            }
        }

        if (ramModules != null && !ramModules.isEmpty() && spec.ramType() != null) {
            String actualRamType = ramModules.get(0).memoryType();
            String actualUpper = actualRamType.toUpperCase(Locale.ROOT);
            String specUpper = spec.ramType().toUpperCase(Locale.ROOT);
            boolean ramMatches = specUpper.contains(actualUpper)
                    || (actualUpper.startsWith("LPDDR") && specUpper.contains("LPDDR"));
            if (!actualRamType.isBlank() && !actualRamType.equals("Unknown") && !ramMatches) {
                findings.add(new Finding(
                        DiagnosticSeverity.INFO,
                        "Loại RAM Laptop",
                        String.format("Máy chạy %s (dòng %s hỗ trợ %s)", actualRamType, spec.modelName(), spec.ramType()),
                        "Xác nhận đúng biến thể phần cứng của máy."
                ));
            }
        }
    }

    public StressModels.MiningRiskAssessment assessMiningRisk(
            List<GpuInfo> gpus,
            List<StressModels.StressSample> samples
    ) {
        GpuInfo target = gpus.stream()
                .filter(GpuInfo::discreteGpu)
                .findFirst()
                .orElse(gpus.isEmpty() ? null : gpus.get(0));
        if (target == null) {
            return new StressModels.MiningRiskAssessment("Không có GPU rời", 0, DiagnosticSeverity.INFO,
                    "Không áp dụng", List.of("Hệ thống không có card đồ họa rời."));
        }

        Optional<SpecDatabase.GpuSpecEntry> gpuSpec = db.findGpuByPciId(target.vendorId(), target.deviceId())
                .or(() -> db.findGpuByReportedName(target.name(), false));

        int score = 0;
        List<String> indicators = new ArrayList<>();

        if (gpuSpec.isPresent() && gpuSpec.get().miningRiskTarget()) {
            score += 15;
            indicators.add("Model GPU nằm trong nhóm card từng được ưa chuộng để đào coin (" + gpuSpec.get().canonicalName() + ").");
        }

        double maxHotspotDelta = 0.0;
        double maxVramTemp = 0.0;
        double maxCoreTemp = 0.0;
        boolean fanStuckDetected = false;
        boolean fanSensorPresent = false;
        boolean vramSensorPresent = false;

        for (StressModels.StressSample s : samples) {
            if (s.gpuCoreTempC() != null) {
                maxCoreTemp = Math.max(maxCoreTemp, s.gpuCoreTempC());
            }
            if (s.gpuCoreTempC() != null && s.gpuHotspotTempC() != null) {
                maxHotspotDelta = Math.max(maxHotspotDelta, s.gpuHotspotTempC() - s.gpuCoreTempC());
            }
            if (s.gpuVramTempC() != null) {
                vramSensorPresent = true;
                maxVramTemp = Math.max(maxVramTemp, s.gpuVramTempC());
            }
            if (s.gpuFanPwmPct() != null && s.gpuFanRpm() != null) {
                fanSensorPresent = true;
                if (s.gpuFanPwmPct() >= 60.0 && s.gpuFanRpm() < 600.0) {
                    fanStuckDetected = true;
                }
            }
        }

        if (maxHotspotDelta >= 25.0) {
            score += 35;
            indicators.add(String.format(Locale.ROOT,
                    "Chênh lệch Core vs Hotspot rất lớn (%.1f°C >= 25°C) — dấu hiệu keo tản nhiệt khô/lệch hoặc tản mòn.",
                    maxHotspotDelta));
        } else if (maxHotspotDelta >= 17.0) {
            score += 18;
            indicators.add(String.format(Locale.ROOT,
                    "Chênh lệch Core vs Hotspot hơi cao (%.1f°C).", maxHotspotDelta));
        }

        if (vramSensorPresent) {
            if (maxVramTemp >= 102.0) {
                score += 35;
                indicators.add(String.format(Locale.ROOT,
                        "Nhiệt độ VRAM rất cao (%.1f°C >= 102°C) — thermal pad VRAM có thể đã chảy dầu/chai.", maxVramTemp));
            } else if (maxVramTemp >= 92.0) {
                score += 15;
                indicators.add(String.format(Locale.ROOT,
                        "Nhiệt độ VRAM khá nóng (%.1f°C).", maxVramTemp));
            } else if (maxVramTemp > 0) {
                indicators.add(String.format(Locale.ROOT, "Nhiệt độ VRAM ổn định (tối đa %.1f°C).", maxVramTemp));
            }
        } else {
            indicators.add("Card không lộ cảm biến nhiệt độ VRAM Junction (phổ biến trên các dòng GTX / RTX GDDR6 thường).");
        }

        if (fanStuckDetected) {
            score += 35;
            indicators.add("Quạt GPU quay yếu/kẹt dù PWM đã kích >= 60% — dấu hiệu khô dầu hoặc mòn bạc đạn quạt.");
        } else if (!fanSensorPresent) {
            indicators.add("Không đọc được tốc độ RPM quạt GPU qua phần mềm.");
        }

        if (maxCoreTemp >= 86.0) {
            score += 20;
            indicators.add(String.format(Locale.ROOT, "Nhiệt độ Core GPU vọt lên %.1f°C trong stress test ngắn.", maxCoreTemp));
        }

        if (target.vbiosVersion() != null && target.vbiosVersion().toLowerCase(Locale.ROOT).contains("mod")) {
            score += 30;
            indicators.add("Chuỗi VBIOS có dấu hiệu tùy biến: " + target.vbiosVersion());
        }

        score = Math.min(100, score);
        DiagnosticSeverity severity;
        String level;
        if (score >= 55) {
            severity = DiagnosticSeverity.FAIL;
            level = "RỦI RO CAO (" + score + "/100)";
        } else if (score >= 30) {
            severity = DiagnosticSeverity.WARN;
            level = "CẦN LƯU Ý (" + score + "/100)";
        } else {
            severity = DiagnosticSeverity.PASS;
            level = "THẤP / BÌNH THƯỜNG (" + score + "/100)";
            if (indicators.isEmpty()) {
                indicators.add("Nhiệt độ và quạt GPU hoạt động ổn định trong bài test tải nặng.");
            }
        }

        return new StressModels.MiningRiskAssessment(target.name(), score, severity, level, indicators);
    }

    public StressModels.PsuAssessment assessPsu(
            CpuInfo cpu,
            List<GpuInfo> gpus,
            List<StressModels.StressSample> samples
    ) {
        return assessPsu(cpu, gpus, samples, false);
    }

    public StressModels.PsuAssessment assessPsu(
            CpuInfo cpu,
            List<GpuInfo> gpus,
            List<StressModels.StressSample> samples,
            boolean isLaptop
    ) {
        int peakWatts = estimatePeakSystemWatts(cpu, gpus, isLaptop);
        int recPower = isLaptop ? recommendLaptopAdapterWatts(peakWatts) : recommendPsuWattage(peakWatts);

        Double min12 = null, max12 = null, min5 = null, min33 = null;
        for (StressModels.StressSample s : samples) {
            if (s.volt12V() != null) {
                min12 = min12 == null ? s.volt12V() : Math.min(min12, s.volt12V());
                max12 = max12 == null ? s.volt12V() : Math.max(max12, s.volt12V());
            }
            if (s.volt5V() != null) {
                min5 = min5 == null ? s.volt5V() : Math.min(min5, s.volt5V());
            }
            if (s.volt33V() != null) {
                min33 = min33 == null ? s.volt33V() : Math.min(min33, s.volt33V());
            }
        }

        List<String> notes = new ArrayList<>();
        if (isLaptop) {
            notes.add(String.format("Công suất đỉnh ước tính laptop: ~%dW -> Khuyến nghị củ sạc AC từ %dW trở lên (không áp dụng chuẩn PSU ATX desktop).", peakWatts, recPower));
        } else {
            notes.add(String.format("Công suất đỉnh ước tính toàn hệ thống: ~%dW -> Khuyến nghị PSU tối thiểu: %dW.", peakWatts, recPower));
        }

        DiagnosticSeverity severity = DiagnosticSeverity.PASS;
        if (min12 != null) {
            if (min12 < 11.40 || max12 > 12.60) {
                severity = DiagnosticSeverity.FAIL;
                notes.add(String.format(Locale.ROOT,
                        "Đường +12V vượt ngưỡng chuẩn ATX (±5%%: 11.40V–12.60V): đo được %.2fV – %.2fV! Nguồn sụt áp nặng hoặc cảm biến sai.",
                        min12, max12));
            } else if (min12 < 11.65) {
                severity = DiagnosticSeverity.WARN;
                notes.add(String.format(Locale.ROOT, "Đường +12V hơi tụt khi tải nặng (thấp nhất %.2fV).", min12));
            } else {
                notes.add(String.format(Locale.ROOT, "Đường +12V ổn định trong chuẩn ATX (%.2fV – %.2fV).", min12, max12));
            }
        } else {
            severity = DiagnosticSeverity.INFO;
            notes.add(isLaptop
                    ? "Laptop sử dụng mạch nguồn/sạc EC nội bộ nên không lộ rail ATX +12V/+5V/+3.3V qua SuperIO. Nên cắm sạc khi stress để kiểm tra xem pin có bị tụt % hay không."
                    : "Mainboard không lộ cảm biến điện áp +12V/+5V/+3.3V qua SuperIO.");
        }

        if (min5 != null && min5 < 4.75) {
            severity = DiagnosticSeverity.FAIL;
            notes.add(String.format(Locale.ROOT, "Đường +5V tụt dưới ngưỡng 4.75V (%.2fV).", min5));
        }
        if (min33 != null && min33 < 3.135) {
            severity = DiagnosticSeverity.FAIL;
            notes.add(String.format(Locale.ROOT, "Đường +3.3V tụt dưới ngưỡng 3.135V (%.2fV).", min33));
        }

        String summary;
        if (isLaptop) {
            summary = switch (severity) {
                case FAIL -> "Phát hiện sụt áp đường nguồn bất thường khi tải nặng!";
                case WARN -> "Điện áp nguồn hơi sụt nhẹ khi tải — kiểm tra lại củ sạc AC đi kèm.";
                default -> String.format("Laptop dùng củ sạc AC rời (khuyến nghị sạc tối thiểu %dW cho tải đỉnh ~%dW).", recPower, peakWatts);
            };
        } else {
            summary = switch (severity) {
                case FAIL -> "Phát hiện sụt áp đường nguồn vượt ngưỡng an toàn khi tải nặng!";
                case WARN -> "Điện áp nguồn hơi sụt nhẹ khi tải — kiểm tra thêm tem PSU thực tế.";
                case PASS -> String.format("Điện áp nguồn ổn định; hệ thống cần tối thiểu PSU %dW.", recPower);
                default -> String.format("Khuyến nghị PSU tối thiểu %dW (không có cảm biến rail điện áp).", recPower);
            };
        }

        return new StressModels.PsuAssessment(
                peakWatts, recPower, min12, max12, min5, min33, severity, summary, notes);
    }

    public int estimatePeakSystemWatts(CpuInfo cpu, List<GpuInfo> gpus) {
        return estimatePeakSystemWatts(cpu, gpus, false);
    }

    public int estimatePeakSystemWatts(CpuInfo cpu, List<GpuInfo> gpus, boolean isLaptop) {
        int cpuW = isLaptop ? 35 : 65;
        if (cpu != null) {
            cpuW = db.findCpuSpec(cpu.name())
                    .map(c -> Math.max(c.tdpWatts(), c.maxPl2Watts()))
                    .orElse(cpuW);
        }
        int gpuW = 0;
        if (gpus != null) {
            for (GpuInfo g : gpus) {
                if (g.discreteGpu()) {
                    gpuW += db.findGpuByPciId(g.vendorId(), g.deviceId())
                            .or(() -> db.findGpuByReportedName(g.name(), isLaptop))
                            .map(SpecDatabase.GpuSpecEntry::tdpWatts)
                            .orElse(isLaptop ? 65 : 120);
                }
            }
        }
        int overhead = isLaptop ? 25 : 75;
        return cpuW + gpuW + overhead;
    }

    public static int recommendLaptopAdapterWatts(int peakWatts) {
        int raw = (int) Math.ceil(peakWatts * 1.15);
        int[] adapterTiers = { 45, 65, 90, 100, 135, 170, 230, 300, 330 };
        for (int tier : adapterTiers) {
            if (tier >= raw) {
                return tier;
            }
        }
        return ((raw + 49) / 50) * 50;
    }

    public static int recommendPsuWattage(int peakWatts) {
        int raw = (int) Math.ceil(peakWatts * 1.35);
        int[] standardTiers = { 450, 500, 550, 650, 750, 850, 1000, 1200, 1500 };
        for (int tier : standardTiers) {
            if (tier >= raw) {
                return tier;
            }
        }
        return ((raw + 99) / 100) * 100;
    }
}
