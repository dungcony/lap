package com.laptopchecker.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class ProcessRunner {
    private ProcessRunner() {
    }

    public record CommandResult(int exitCode, String stdout, String stderr, boolean timedOut) {
        public boolean isSuccess() {
            return !timedOut && exitCode == 0;
        }
    }

    public static CommandResult run(List<String> command, Duration timeout) {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(false);
        try {
            Process process = pb.start();
            // Close stdin immediately so interactive tools never block waiting for input.
            process.getOutputStream().close();

            StringBuilder stdout = new StringBuilder();
            StringBuilder stderr = new StringBuilder();

            Thread outThread = new Thread(() -> readStream(process.getInputStream(), stdout), "cmd-out");
            Thread errThread = new Thread(() -> readStream(process.getErrorStream(), stderr), "cmd-err");
            outThread.setDaemon(true);
            errThread.setDaemon(true);
            outThread.start();
            errThread.start();

            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                outThread.join(500);
                errThread.join(500);
                return new CommandResult(-1, stdout.toString(), stderr.toString(), true);
            }

            outThread.join(1000);
            errThread.join(1000);
            return new CommandResult(process.exitValue(), stdout.toString(), stderr.toString(), false);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new CommandResult(-1, "", ex.getMessage(), false);
        } catch (IOException ex) {
            return new CommandResult(-1, "", ex.getMessage(), false);
        }
    }

    public static CommandResult runPowerShell(String script, Duration timeout) {
        if (!ToolLocator.isWindows()) {
            return new CommandResult(-1, "", "Not running on Windows", false);
        }
        String wrapped = "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; " + script;
        List<String> cmd = new ArrayList<>();
        cmd.add("powershell.exe");
        cmd.add("-NoProfile");
        cmd.add("-NonInteractive");
        cmd.add("-ExecutionPolicy");
        cmd.add("Bypass");
        cmd.add("-Command");
        cmd.add(wrapped);
        return run(cmd, timeout);
    }

    private static void readStream(java.io.InputStream is, StringBuilder target) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!target.isEmpty()) {
                    target.append('\n');
                }
                target.append(line);
            }
        } catch (IOException ignored) {
        }
    }
}
