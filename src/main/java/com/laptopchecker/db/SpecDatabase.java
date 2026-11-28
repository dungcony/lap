package com.laptopchecker.db;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class SpecDatabase {
    private static final SpecDatabase INSTANCE = new SpecDatabase();

    public record GpuSpecEntry(
            String id,
            String vendorId,
            List<String> deviceIds,
            String canonicalName,
            List<String> nameAliases,
            boolean isLaptop,
            List<Integer> vramMbOptions,
            int busWidthBits,
            int tdpWatts,
            int pcieGen,
            int pcieLanes,
            int tier,
            boolean miningRiskTarget,
            boolean commonFakeDonor
    ) {
    }

    public record CpuSpecEntry(
            String pattern,
            String generation,
            int tdpWatts,
            int maxPl2Watts,
            int maxRamMhz,
            int tier
    ) {
    }

    public record SsdProtocolBaseline(
            String label,
            double minReadMb,
            double typicalReadMb,
            double minWriteMb,
            double typicalWriteMb
    ) {
    }

    public record SsdModelEntry(
            String pattern,
            String brand,
            String protocol,
            double ratedReadMb,
            double ratedWriteMb,
            List<Integer> capacitiesGb
    ) {
    }

    public record SsdDbWrapper(
            Map<String, SsdProtocolBaseline> protocols,
            List<SsdModelEntry> models
    ) {
    }

    public record LaptopSpecEntry(
            String manufacturer,
            String modelName,
            List<String> patterns,
            int releaseYear,
            List<String> expectedCpuHints,
            String ramType,
            List<Integer> expectedRamGbOptions,
            List<Integer> expectedStorageGbOptions,
            int expectedBatteryWhMin,
            int expectedBatteryWhMax,
            String warrantyUrlTemplate
    ) {
    }

    private final List<GpuSpecEntry> gpus;
    private final List<CpuSpecEntry> cpus;
    private final Map<String, SsdProtocolBaseline> ssdProtocols;
    private final List<SsdModelEntry> ssdModels;
    private final List<LaptopSpecEntry> laptops;

    private SpecDatabase() {
        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.gpus = readResource(mapper, "/db/gpus.json", new TypeReference<>() {}, List.of());
        this.cpus = readResource(mapper, "/db/cpus.json", new TypeReference<>() {}, List.of());
        SsdDbWrapper ssdDb = readResource(mapper, "/db/ssds.json", new TypeReference<>() {},
                new SsdDbWrapper(Map.of(), List.of()));
        this.ssdProtocols = ssdDb.protocols() != null ? ssdDb.protocols() : Map.of();
        this.ssdModels = ssdDb.models() != null ? ssdDb.models() : List.of();
        this.laptops = readResource(mapper, "/db/laptops.json", new TypeReference<>() {}, List.of());
    }

    public static SpecDatabase getInstance() {
        return INSTANCE;
    }

    private <T> T readResource(ObjectMapper mapper, String path, TypeReference<T> typeRef, T fallback) {
        try (InputStream is = SpecDatabase.class.getResourceAsStream(path)) {
            if (is == null) {
                return fallback;
            }
            return mapper.readValue(is, typeRef);
        } catch (IOException ex) {
            return fallback;
        }
    }

    public List<GpuSpecEntry> gpus() {
        return Collections.unmodifiableList(gpus);
    }

    public Optional<GpuSpecEntry> findGpuByPciId(String vendorId, String deviceId) {
        if (vendorId == null || deviceId == null) {
            return Optional.empty();
        }
        String ven = vendorId.trim().toUpperCase(Locale.ROOT);
        String dev = deviceId.trim().toUpperCase(Locale.ROOT);
        return gpus.stream()
                .filter(g -> ven.equalsIgnoreCase(g.vendorId())
                        && g.deviceIds() != null
                        && g.deviceIds().stream().anyMatch(d -> d.equalsIgnoreCase(dev)))
                .findFirst();
    }

    public Optional<GpuSpecEntry> findGpuByReportedName(String reportedName, boolean preferLaptop) {
        if (reportedName == null || reportedName.isBlank()) {
            return Optional.empty();
        }
        String upper = reportedName.toUpperCase(Locale.ROOT);
        List<GpuSpecEntry> matches = gpus.stream()
                .filter(g -> g.nameAliases() != null && g.nameAliases().stream()
                        .anyMatch(alias -> upper.contains(alias.toUpperCase(Locale.ROOT))))
                .toList();
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        // Prefer longest alias match so "GTX 1050 Ti" beats "GTX 1050".
        return matches.stream()
                .sorted((a, b) -> {
                    int lenA = maxMatchingAliasLen(a, upper);
                    int lenB = maxMatchingAliasLen(b, upper);
                    if (lenA != lenB) {
                        return Integer.compare(lenB, lenA);
                    }
                    boolean lapA = a.isLaptop() == preferLaptop || upper.contains("MOBILE") || upper.contains("LAPTOP");
                    boolean lapB = b.isLaptop() == preferLaptop || upper.contains("MOBILE") || upper.contains("LAPTOP");
                    return Boolean.compare(lapB, lapA);
                })
                .findFirst();
    }

    private int maxMatchingAliasLen(GpuSpecEntry entry, String upperName) {
        return entry.nameAliases().stream()
                .filter(alias -> upperName.contains(alias.toUpperCase(Locale.ROOT)))
                .mapToInt(String::length)
                .max()
                .orElse(0);
    }

    public Optional<CpuSpecEntry> findCpuSpec(String cpuName) {
        if (cpuName == null || cpuName.isBlank()) {
            return Optional.empty();
        }
        String upper = cpuName.toUpperCase(Locale.ROOT);
        return cpus.stream()
                .filter(c -> upper.contains(c.pattern().toUpperCase(Locale.ROOT)))
                .findFirst();
    }

    public Optional<SsdModelEntry> findSsdModel(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return Optional.empty();
        }
        String upper = modelName.toUpperCase(Locale.ROOT);
        return ssdModels.stream()
                .filter(m -> upper.contains(m.pattern().toUpperCase(Locale.ROOT)))
                .sorted((a, b) -> Integer.compare(b.pattern().length(), a.pattern().length()))
                .findFirst();
    }

    public Optional<SsdProtocolBaseline> findSsdProtocol(String protocolKey) {
        if (protocolKey == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ssdProtocols.get(protocolKey));
    }

    public Optional<LaptopSpecEntry> findLaptopSpec(String manufacturer, String model, String sku) {
        String combined = ((manufacturer != null ? manufacturer : "") + " "
                + (model != null ? model : "") + " "
                + (sku != null ? sku : "")).toUpperCase(Locale.ROOT).trim();
        if (combined.isBlank()) {
            return Optional.empty();
        }
        return laptops.stream()
                .filter(l -> l.patterns() != null && l.patterns().stream()
                        .anyMatch(p -> combined.contains(p.toUpperCase(Locale.ROOT))))
                .sorted((a, b) -> {
                    int maxA = a.patterns().stream().filter(p -> combined.contains(p.toUpperCase(Locale.ROOT)))
                            .mapToInt(String::length).max().orElse(0);
                    int maxB = b.patterns().stream().filter(p -> combined.contains(p.toUpperCase(Locale.ROOT)))
                            .mapToInt(String::length).max().orElse(0);
                    return Integer.compare(maxB, maxA);
                })
                .findFirst();
    }
}
