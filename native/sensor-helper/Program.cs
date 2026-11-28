using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Management;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using LibreHardwareMonitor.Hardware;

namespace HardwareSensorHelper
{
    internal sealed class UpdateVisitor : IVisitor
    {
        public void VisitComputer(IComputer computer)
        {
            computer.Traverse(this);
        }

        public void VisitHardware(IHardware hardware)
        {
            try
            {
                hardware.Update();
                foreach (IHardware subHardware in hardware.SubHardware)
                {
                    VisitHardware(subHardware);
                }
            }
            catch
            {
                // Ignore individual sensor driver failures so unaffected hardware still reports.
            }
        }

        public void VisitSensor(ISensor sensor) { }
        public void VisitParameter(IParameter parameter) { }
    }

    internal static class Program
    {
        private static int Main(string[] args)
        {
            Console.OutputEncoding = Encoding.UTF8;
            bool streamMode = false;
            int intervalMs = 1000;

            for (int i = 0; i < args.Length; i++)
            {
                if (args[i] == "--stream")
                {
                    streamMode = true;
                    if (i + 1 < args.Length && int.TryParse(args[i + 1], out int parsed) && parsed >= 250)
                    {
                        intervalMs = parsed;
                        i++;
                    }
                }
            }

            var warnings = new List<string>();
            var computer = new Computer
            {
                IsCpuEnabled = true,
                IsGpuEnabled = true,
                IsMotherboardEnabled = true,
                IsMemoryEnabled = true,
                IsStorageEnabled = true,
                IsControllerEnabled = true,
                IsBatteryEnabled = true
            };

            try
            {
                computer.Open();
            }
            catch (Exception ex)
            {
                warnings.Add("Cảnh báo khởi tạo driver cảm biến: " + ex.Message);
            }

            var visitor = new UpdateVisitor();
            var serializer = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
            var wmiGpuMap = LoadWmiGpuMetadata();
            var fallbackTelemetry = new FallbackCpuTelemetry();

            // Prime sensors and performance counters so delta/rate values initialize before first reading.
            computer.Accept(visitor);
            Thread.Sleep(250);
            if (streamMode)
            {
                computer.Accept(visitor);
            }

            if (!streamMode)
            {
                var snapshot = BuildSnapshot(computer, wmiGpuMap, warnings, fallbackTelemetry);
                Console.WriteLine(serializer.Serialize(snapshot));
                fallbackTelemetry.Dispose();
                SafeClose(computer);
                return 0;
            }

            using var cts = new CancellationTokenSource();
            Task.Run(() =>
            {
                try
                {
                    while (Console.In.ReadLine() != null)
                    {
                        // Parent keeps stdin open until streaming should stop.
                    }
                }
                catch
                {
                }
                cts.Cancel();
            });

            while (!cts.IsCancellationRequested)
            {
                computer.Accept(visitor);
                var snapshot = BuildSnapshot(computer, wmiGpuMap, warnings, fallbackTelemetry);
                Console.WriteLine(serializer.Serialize(snapshot));
                Console.Out.Flush();
                Thread.Sleep(intervalMs);
            }

            fallbackTelemetry.Dispose();
            SafeClose(computer);
            return 0;
        }

        private static void SafeClose(Computer computer)
        {
            try
            {
                computer.Close();
            }
            catch
            {
            }
        }

        private static Dictionary<string, object> BuildSnapshot(
            Computer computer,
            List<Dictionary<string, string>> wmiGpuList,
            List<string> baseWarnings,
            FallbackCpuTelemetry fallbackTelemetry)
        {
            var localWarnings = new List<string>(baseWarnings);
            var cpuObj = new Dictionary<string, object>();
            var gpuList = new List<Dictionary<string, object>>();
            var storageList = new List<Dictionary<string, object>>();
            var mbObj = new Dictionary<string, object>();
            var mbFans = new List<double>();
            var allHardware = FlattenHardware(computer.Hardware);

            foreach (IHardware hw in allHardware)
            {
                if (hw.HardwareType == HardwareType.Cpu)
                {
                    PopulateCpu(hw, cpuObj, localWarnings);
                }
                else if (hw.HardwareType == HardwareType.GpuNvidia ||
                         hw.HardwareType == HardwareType.GpuAmd ||
                         hw.HardwareType == HardwareType.GpuIntel)
                {
                    gpuList.Add(BuildGpu(hw, wmiGpuList));
                }
                else if (hw.HardwareType == HardwareType.Motherboard ||
                         hw.HardwareType == HardwareType.SuperIO)
                {
                    PopulateMotherboard(hw, mbObj, mbFans);
                }
                else if (hw.HardwareType == HardwareType.Storage)
                {
                    storageList.Add(BuildStorage(hw));
                }
            }

            fallbackTelemetry.ApplyFallbacks(cpuObj, localWarnings);

            if (cpuObj.Count > 0 && !cpuObj.ContainsKey("packageTempC") &&
                (!cpuObj.ContainsKey("coreTemps") || ((List<double>)cpuObj["coreTemps"]).Count == 0))
            {
                localWarnings.Add("Không đọc được cảm biến nhiệt độ nhân CPU (WinRing0 bị Windows Defender/VBS chặn và máy không lộ ACPI ThermalZone).");
            }

            mbObj["fansRpm"] = mbFans;

            return new Dictionary<string, object>
            {
                ["timestampMs"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                ["cpu"] = cpuObj,
                ["gpus"] = gpuList,
                ["motherboard"] = mbObj,
                ["storages"] = storageList,
                ["warnings"] = localWarnings.Distinct().ToList()
            };
        }

        private static List<IHardware> FlattenHardware(IList<IHardware> roots)
        {
            var result = new List<IHardware>();
            foreach (var hw in roots)
            {
                result.Add(hw);
                if (hw.SubHardware != null && hw.SubHardware.Length > 0)
                {
                    result.AddRange(FlattenHardware(hw.SubHardware));
                }
            }
            return result;
        }

        private static void PopulateCpu(IHardware hw, Dictionary<string, object> cpuObj, List<string> warnings)
        {
            cpuObj["name"] = hw.Name;
            var coreTemps = new List<double>();
            var coreClocks = new List<double>();
            double? pkgTemp = null;
            double? pkgPower = null;
            double? totalLoad = null;
            bool thermalThrottle = false;

            foreach (ISensor sensor in hw.Sensors)
            {
                if (!sensor.Value.HasValue) continue;
                double val = Math.Round(sensor.Value.Value, 2);
                string sName = sensor.Name ?? "";

                if (sensor.SensorType == SensorType.Temperature)
                {
                    if (sName.IndexOf("Package", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        sName.IndexOf("Tctl", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        sName.IndexOf("Tdie", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        sName.IndexOf("Average", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        if (!pkgTemp.HasValue || val > pkgTemp.Value) pkgTemp = val;
                    }
                    else if (sName.IndexOf("Core", StringComparison.OrdinalIgnoreCase) >= 0 ||
                             sName.IndexOf("CCD", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        coreTemps.Add(val);
                    }
                }
                else if (sensor.SensorType == SensorType.Clock)
                {
                    if (sName.IndexOf("Core", StringComparison.OrdinalIgnoreCase) >= 0 && val > 100)
                    {
                        coreClocks.Add(val);
                    }
                }
                else if (sensor.SensorType == SensorType.Power)
                {
                    if (sName.IndexOf("Package", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        sName.IndexOf("PPT", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        pkgPower = val;
                    }
                }
                else if (sensor.SensorType == SensorType.Load)
                {
                    if (sName.IndexOf("Total", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        totalLoad = val;
                    }
                }
                else if (sensor.SensorType == SensorType.Factor)
                {
                    if (sName.IndexOf("Thermal", StringComparison.OrdinalIgnoreCase) >= 0 && val > 0)
                    {
                        thermalThrottle = true;
                    }
                }
            }

            if (!pkgTemp.HasValue && coreTemps.Count > 0)
            {
                pkgTemp = coreTemps.Max();
            }

            if (pkgTemp.HasValue) cpuObj["packageTempC"] = pkgTemp.Value;
            if (coreTemps.Count > 0)
            {
                cpuObj["coreTemps"] = coreTemps;
                cpuObj["maxCoreTempC"] = coreTemps.Max();
            }
            if (coreClocks.Count > 0)
            {
                cpuObj["avgClockMhz"] = Math.Round(coreClocks.Average(), 1);
                cpuObj["maxClockMhz"] = Math.Round(coreClocks.Max(), 1);
            }
            if (pkgPower.HasValue) cpuObj["packagePowerW"] = pkgPower.Value;
            if (totalLoad.HasValue) cpuObj["loadPct"] = totalLoad.Value;
            cpuObj["thermalThrottle"] = thermalThrottle;
        }

        private static Dictionary<string, object> BuildGpu(IHardware hw, List<Dictionary<string, string>> wmiGpuList)
        {
            var gpu = new Dictionary<string, object>
            {
                ["name"] = hw.Name,
                ["vendor"] = hw.HardwareType.ToString()
            };

            double? coreTemp = null;
            double? hotspotTemp = null;
            double? vramTemp = null;
            double? coreClock = null;
            double? memClock = null;
            double? loadPct = null;
            double? powerW = null;
            double? fanRpm = null;
            double? fanPwmPct = null;
            double? vramUsedMb = null;
            double? vramTotalMb = null;

            foreach (ISensor sensor in hw.Sensors)
            {
                if (!sensor.Value.HasValue) continue;
                double val = Math.Round(sensor.Value.Value, 2);
                string sName = sensor.Name ?? "";

                switch (sensor.SensorType)
                {
                    case SensorType.Temperature:
                        if (sName.IndexOf("Hot Spot", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            sName.IndexOf("Hotspot", StringComparison.OrdinalIgnoreCase) >= 0)
                            hotspotTemp = val;
                        else if (sName.IndexOf("Memory", StringComparison.OrdinalIgnoreCase) >= 0 ||
                                 sName.IndexOf("VRAM", StringComparison.OrdinalIgnoreCase) >= 0)
                            vramTemp = val;
                        else if (sName.IndexOf("Core", StringComparison.OrdinalIgnoreCase) >= 0 ||
                                 sName.IndexOf("GPU", StringComparison.OrdinalIgnoreCase) >= 0)
                            coreTemp = val;
                        break;

                    case SensorType.Clock:
                        if (sName.IndexOf("Core", StringComparison.OrdinalIgnoreCase) >= 0) coreClock = val;
                        else if (sName.IndexOf("Memory", StringComparison.OrdinalIgnoreCase) >= 0) memClock = val;
                        break;

                    case SensorType.Load:
                        if (sName.IndexOf("GPU Core", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            sName.Equals("D3D 3D", StringComparison.OrdinalIgnoreCase))
                            loadPct = !loadPct.HasValue ? val : Math.Max(loadPct.Value, val);
                        break;

                    case SensorType.Power:
                        if (sName.IndexOf("Package", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            sName.IndexOf("Core", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            sName.IndexOf("GPU", StringComparison.OrdinalIgnoreCase) >= 0)
                            powerW = !powerW.HasValue ? val : Math.Max(powerW.Value, val);
                        break;

                    case SensorType.Fan:
                        if (!fanRpm.HasValue || val > fanRpm.Value) fanRpm = val;
                        break;

                    case SensorType.Control:
                        if (sName.IndexOf("Fan", StringComparison.OrdinalIgnoreCase) >= 0)
                            fanPwmPct = !fanPwmPct.HasValue ? val : Math.Max(fanPwmPct.Value, val);
                        break;

                    case SensorType.SmallData:
                        if (sName.IndexOf("GPU Memory Used", StringComparison.OrdinalIgnoreCase) >= 0) vramUsedMb = val;
                        else if (sName.IndexOf("GPU Memory Total", StringComparison.OrdinalIgnoreCase) >= 0) vramTotalMb = val;
                        break;
                }
            }

            if (coreTemp.HasValue) gpu["coreTempC"] = coreTemp.Value;
            if (hotspotTemp.HasValue) gpu["hotspotTempC"] = hotspotTemp.Value;
            if (vramTemp.HasValue) gpu["vramTempC"] = vramTemp.Value;
            if (coreClock.HasValue) gpu["coreClockMhz"] = coreClock.Value;
            if (memClock.HasValue) gpu["memoryClockMhz"] = memClock.Value;
            if (loadPct.HasValue) gpu["loadPct"] = loadPct.Value;
            if (powerW.HasValue) gpu["powerW"] = powerW.Value;
            if (fanRpm.HasValue) gpu["fanRpm"] = fanRpm.Value;
            if (fanPwmPct.HasValue) gpu["fanPwmPct"] = fanPwmPct.Value;
            if (vramUsedMb.HasValue) gpu["vramUsedMb"] = vramUsedMb.Value;
            if (vramTotalMb.HasValue) gpu["vramTotalMb"] = vramTotalMb.Value;

            // Match WMI PNPDeviceID so Java receives exact PCI Vendor/Device/SubSystem IDs.
            var matchedWmi = FindMatchingWmiGpu(hw.Name, wmiGpuList);
            if (matchedWmi != null)
            {
                foreach (var kv in matchedWmi)
                {
                    gpu[kv.Key] = kv.Value;
                }
            }

            try
            {
                string report = hw.GetReport();
                if (!string.IsNullOrEmpty(report))
                {
                    ExtractReportHints(report, gpu);
                }
            }
            catch
            {
            }

            return gpu;
        }

        private static void ExtractReportHints(string report, Dictionary<string, object> gpu)
        {
            using var reader = new StringReader(report);
            string line;
            while ((line = reader.ReadLine()) != null)
            {
                string trimmed = line.Trim();
                if (trimmed.StartsWith("BIOS Version:", StringComparison.OrdinalIgnoreCase) ||
                    trimmed.StartsWith("VBIOS Version:", StringComparison.OrdinalIgnoreCase))
                {
                    int idx = trimmed.IndexOf(':');
                    if (idx >= 0) gpu["vbiosVersion"] = trimmed.Substring(idx + 1).Trim();
                }
                else if (trimmed.StartsWith("Driver Version:", StringComparison.OrdinalIgnoreCase))
                {
                    int idx = trimmed.IndexOf(':');
                    if (idx >= 0) gpu["driverVersion"] = trimmed.Substring(idx + 1).Trim();
                }
                else if (trimmed.StartsWith("PCIe", StringComparison.OrdinalIgnoreCase) &&
                         trimmed.IndexOf("Link", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    gpu["pcieLinkInfo"] = trimmed;
                }
            }
        }

        private static void PopulateMotherboard(IHardware hw, Dictionary<string, object> mbObj, List<double> mbFans)
        {
            if (hw.HardwareType == HardwareType.Motherboard && !mbObj.ContainsKey("name"))
            {
                mbObj["name"] = hw.Name;
            }

            foreach (ISensor sensor in hw.Sensors)
            {
                if (!sensor.Value.HasValue) continue;
                double val = Math.Round(sensor.Value.Value, 3);
                string sName = sensor.Name ?? "";

                if (sensor.SensorType == SensorType.Voltage)
                {
                    if ((sName.IndexOf("+12V", StringComparison.OrdinalIgnoreCase) >= 0 ||
                         sName.IndexOf("12V", StringComparison.OrdinalIgnoreCase) >= 0) && val > 9.0 && val < 14.5)
                    {
                        mbObj["volt12V"] = val;
                    }
                    else if ((sName.IndexOf("+5V", StringComparison.OrdinalIgnoreCase) >= 0 ||
                              sName.IndexOf("5V", StringComparison.OrdinalIgnoreCase) >= 0) && val > 3.5 && val < 6.5)
                    {
                        mbObj["volt5V"] = val;
                    }
                    else if ((sName.IndexOf("+3.3V", StringComparison.OrdinalIgnoreCase) >= 0 ||
                              sName.IndexOf("3.3V", StringComparison.OrdinalIgnoreCase) >= 0 ||
                              sName.Equals("3VCC", StringComparison.OrdinalIgnoreCase)) && val > 2.5 && val < 4.2)
                    {
                        mbObj["volt33V"] = val;
                    }
                    else if (sName.IndexOf("VCore", StringComparison.OrdinalIgnoreCase) >= 0 ||
                             sName.IndexOf("CPU Core", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        mbObj["vcoreV"] = val;
                    }
                }
                else if (sensor.SensorType == SensorType.Fan && val > 0)
                {
                    mbFans.Add(Math.Round(val, 0));
                }
            }
        }

        private static Dictionary<string, object> BuildStorage(IHardware hw)
        {
            var st = new Dictionary<string, object>
            {
                ["name"] = hw.Name
            };

            foreach (ISensor sensor in hw.Sensors)
            {
                if (!sensor.Value.HasValue) continue;
                double val = Math.Round(sensor.Value.Value, 2);
                string sName = sensor.Name ?? "";

                if (sensor.SensorType == SensorType.Temperature && !st.ContainsKey("tempC"))
                {
                    st["tempC"] = val;
                }
                else if (sensor.SensorType == SensorType.Level &&
                         sName.IndexOf("Remaining Life", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    st["remainingLifePct"] = val;
                }
                else if (sensor.SensorType == SensorType.Data &&
                         sName.IndexOf("Total Bytes Written", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    st["totalWrittenGb"] = val;
                }
            }

            return st;
        }

        private static List<Dictionary<string, string>> LoadWmiGpuMetadata()
        {
            var list = new List<Dictionary<string, string>>();
            try
            {
                using var searcher = new ManagementObjectSearcher(
                    "SELECT Name, PNPDeviceID, DriverVersion, AdapterRAM FROM Win32_VideoController");
                foreach (ManagementObject obj in searcher.Get())
                {
                    var item = new Dictionary<string, string>();
                    string name = obj["Name"]?.ToString() ?? "";
                    string pnp = obj["PNPDeviceID"]?.ToString() ?? "";
                    string drv = obj["DriverVersion"]?.ToString() ?? "";

                    item["wmiName"] = name;
                    item["pnpDeviceId"] = pnp;
                    if (!string.IsNullOrEmpty(drv)) item["driverVersion"] = drv;

                    ExtractPciIds(pnp, item);
                    list.Add(item);
                }
            }
            catch
            {
            }
            return list;
        }

        private static void ExtractPciIds(string pnp, Dictionary<string, string> item)
        {
            if (string.IsNullOrEmpty(pnp)) return;
            string upper = pnp.ToUpperInvariant();
            string ven = ExtractSegment(upper, "VEN_", 4);
            string dev = ExtractSegment(upper, "DEV_", 4);
            string sub = ExtractSegment(upper, "SUBSYS_", 8);
            if (!string.IsNullOrEmpty(ven)) item["vendorId"] = ven;
            if (!string.IsNullOrEmpty(dev)) item["deviceId"] = dev;
            if (!string.IsNullOrEmpty(sub)) item["subSystemId"] = sub;
        }

        private static string ExtractSegment(string source, string prefix, int length)
        {
            int idx = source.IndexOf(prefix, StringComparison.Ordinal);
            if (idx < 0 || idx + prefix.Length + length > source.Length) return null;
            return source.Substring(idx + prefix.Length, length);
        }

        private static string NormalizeGpuName(string name)
        {
            if (string.IsNullOrEmpty(name)) return "";
            return name.Replace("(R)", "").Replace("(r)", "")
                .Replace("(TM)", "").Replace("(tm)", "")
                .Trim().ToLowerInvariant();
        }

        private static Dictionary<string, string> FindMatchingWmiGpu(
            string lhmName,
            List<Dictionary<string, string>> wmiList)
        {
            if (string.IsNullOrEmpty(lhmName) || wmiList.Count == 0) return null;
            string normLhm = NormalizeGpuName(lhmName);

            foreach (var w in wmiList)
            {
                string wn = NormalizeGpuName(w.ContainsKey("wmiName") ? w["wmiName"] : "");
                if (!string.IsNullOrEmpty(wn) && (wn == normLhm || wn.Contains(normLhm) || normLhm.Contains(wn)))
                {
                    return w;
                }
            }
            return null;
        }
    }

    internal sealed class FallbackCpuTelemetry : IDisposable
    {
        private readonly double _nominalClockMhz;
        private readonly PerformanceCounter _perfCounter;
        private readonly PerformanceCounter _utilCounter;

        public FallbackCpuTelemetry()
        {
            _nominalClockMhz = ReadNominalClockMhz();
            _perfCounter = InitCounter("Processor Information", "% Processor Performance", "_Total");
            _utilCounter = InitCounter("Processor Information", "% Processor Utility", "_Total")
                ?? InitCounter("Processor Information", "% Processor Time", "_Total");
        }

        public void ApplyFallbacks(Dictionary<string, object> cpuObj, List<string> warnings)
        {
            if (!cpuObj.ContainsKey("packageTempC") &&
                (!cpuObj.ContainsKey("coreTemps") || ((List<double>)cpuObj["coreTemps"]).Count == 0))
            {
                double? acpiTemp = ReadAcpiOrThermalZoneTempC();
                if (acpiTemp.HasValue)
                {
                    cpuObj["packageTempC"] = Math.Round(acpiTemp.Value, 1);
                    warnings.Add("Driver cảm biến lõi CPU (WinRing0) bị Windows chặn; đang dùng cảm biến nhiệt ACPI/WMI hệ thống.");
                }
            }

            if (!cpuObj.ContainsKey("avgClockMhz"))
            {
                double? clockMhz = ReadFallbackClockMhz();
                if (clockMhz.HasValue)
                {
                    cpuObj["avgClockMhz"] = clockMhz.Value;
                    if (!cpuObj.ContainsKey("maxClockMhz"))
                    {
                        cpuObj["maxClockMhz"] = clockMhz.Value;
                    }
                }
            }

            if (!cpuObj.ContainsKey("loadPct") && _utilCounter != null)
            {
                try
                {
                    double load = Math.Max(0.0, Math.Min(100.0, _utilCounter.NextValue()));
                    cpuObj["loadPct"] = Math.Round(load, 1);
                }
                catch
                {
                }
            }
        }

        private double? ReadFallbackClockMhz()
        {
            if (_perfCounter != null && _nominalClockMhz > 0)
            {
                try
                {
                    float pct = _perfCounter.NextValue();
                    if (pct > 1.0f && pct < 600.0f)
                    {
                        return Math.Round(_nominalClockMhz * pct / 100.0, 1);
                    }
                }
                catch
                {
                }
            }

            try
            {
                using var searcher = new ManagementObjectSearcher("SELECT CurrentClockSpeed FROM Win32_Processor");
                foreach (ManagementObject obj in searcher.Get())
                {
                    if (obj["CurrentClockSpeed"] != null)
                    {
                        double spd = Convert.ToDouble(obj["CurrentClockSpeed"], CultureInfo.InvariantCulture);
                        if (spd > 0) return Math.Round(spd, 1);
                    }
                }
            }
            catch
            {
            }
            return null;
        }

        private static double? ReadAcpiOrThermalZoneTempC()
        {
            double? maxTemp = QueryThermalNamespace(
                @"root\wmi",
                "SELECT CurrentTemperature FROM MSAcpi_ThermalZoneTemperature",
                "CurrentTemperature",
                true);
            if (maxTemp.HasValue) return maxTemp;

            return QueryThermalNamespace(
                @"root\cimv2",
                "SELECT Temperature FROM Win32_PerfFormattedData_Counters_ThermalZoneInformation",
                "Temperature",
                false);
        }

        private static double? QueryThermalNamespace(string ns, string query, string field, bool tenthsOfKelvin)
        {
            double? best = null;
            try
            {
                using var searcher = new ManagementObjectSearcher(ns, query);
                foreach (ManagementObject obj in searcher.Get())
                {
                    if (obj[field] == null) continue;
                    double raw = Convert.ToDouble(obj[field], CultureInfo.InvariantCulture);
                    double c = tenthsOfKelvin || raw > 2000.0 ? (raw / 10.0) - 273.15 : raw - 273.15;
                    if (c >= 10.0 && c <= 120.0)
                    {
                        if (!best.HasValue || c > best.Value) best = c;
                    }
                }
            }
            catch
            {
            }
            return best;
        }

        private static double ReadNominalClockMhz()
        {
            try
            {
                using var searcher = new ManagementObjectSearcher("SELECT MaxClockSpeed, CurrentClockSpeed FROM Win32_Processor");
                foreach (ManagementObject obj in searcher.Get())
                {
                    double maxSpd = obj["MaxClockSpeed"] != null ? Convert.ToDouble(obj["MaxClockSpeed"], CultureInfo.InvariantCulture) : 0;
                    if (maxSpd > 0) return maxSpd;
                    double curSpd = obj["CurrentClockSpeed"] != null ? Convert.ToDouble(obj["CurrentClockSpeed"], CultureInfo.InvariantCulture) : 0;
                    if (curSpd > 0) return curSpd;
                }
            }
            catch
            {
            }
            return 0;
        }

        private static PerformanceCounter InitCounter(string category, string counterName, string instanceName)
        {
            try
            {
                var counter = new PerformanceCounter(category, counterName, instanceName, true);
                counter.NextValue();
                return counter;
            }
            catch
            {
                return null;
            }
        }

        public void Dispose()
        {
            try { _perfCounter?.Dispose(); } catch { }
            try { _utilCounter?.Dispose(); } catch { }
        }
    }
}
