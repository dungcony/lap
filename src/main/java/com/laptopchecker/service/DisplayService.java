package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.DisplayInfo;

import java.awt.DisplayMode;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public final class DisplayService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public List<DisplayInfo> inspectDisplays() {
        List<EdidParser.ParsedEdid> edids = readWindowsEdids();
        Integer brightnessPct = readWindowsBrightness();

        List<DisplayInfo> list = new ArrayList<>();
        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice[] screens = ge.getScreenDevices();

        for (int i = 0; i < screens.length; i++) {
            GraphicsDevice gd = screens[i];
            DisplayMode mode = gd.getDisplayMode();
            EdidParser.ParsedEdid edid = i < edids.size() ? edids.get(i) : null;

            list.add(new DisplayInfo(
                    gd.getIDstring(),
                    edid != null ? edid.monitorName() : "Màn hình #" + (i + 1),
                    edid != null ? edid.manufacturerCode() : "N/A",
                    edid != null ? edid.manufactureWeek() : 0,
                    edid != null ? edid.manufactureYear() : 0,
                    mode.getWidth(),
                    mode.getHeight(),
                    mode.getRefreshRate() > 0 ? mode.getRefreshRate() : 60,
                    mode.getBitDepth() > 0 ? mode.getBitDepth() : 24,
                    edid != null ? edid.physicalWidthCm() : 0,
                    edid != null ? edid.physicalHeightCm() : 0,
                    edid != null ? edid.diagonalInches() : 0.0,
                    i == 0 ? brightnessPct : null
            ));
        }
        return list;
    }

    private List<EdidParser.ParsedEdid> readWindowsEdids() {
        if (!ToolLocator.isWindows()) {
            return List.of();
        }
        String ps = """
                $items = Get-ChildItem -Path 'HKLM:\\SYSTEM\\CurrentControlSet\\Enum\\DISPLAY' -Recurse -ErrorAction SilentlyContinue |
                  Where-Object { $_.PSChildName -eq 'Device Parameters' } |
                  ForEach-Object {
                    $edid = (Get-ItemProperty -Path $_.PSPath -Name 'EDID' -ErrorAction SilentlyContinue).EDID
                    if ($edid) { [Convert]::ToBase64String($edid) }
                  }
                $items | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(6));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }

        List<EdidParser.ParsedEdid> parsed = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(res.stdout());
            if (root.isTextual()) {
                addParsedEdid(root.asText(), parsed);
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    if (n.isTextual()) {
                        addParsedEdid(n.asText(), parsed);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return parsed;
    }

    private static void addParsedEdid(String b64, List<EdidParser.ParsedEdid> out) {
        try {
            byte[] raw = Base64.getDecoder().decode(b64);
            EdidParser.ParsedEdid p = EdidParser.parse(raw);
            if (p != null) {
                out.add(p);
            }
        } catch (IllegalArgumentException ignored) {
        }
    }

    private Integer readWindowsBrightness() {
        if (!ToolLocator.isWindows()) {
            return null;
        }
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(
                "(Get-CimInstance -Namespace root\\wmi -ClassName WmiMonitorBrightness -ErrorAction SilentlyContinue | Select-Object -First 1).CurrentBrightness",
                Duration.ofSeconds(5)
        );
        if (res.isSuccess() && !res.stdout().isBlank()) {
            try {
                return Integer.parseInt(res.stdout().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }
}
