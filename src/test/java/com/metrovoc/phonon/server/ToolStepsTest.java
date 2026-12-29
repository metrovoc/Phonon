package com.metrovoc.phonon.server;

import com.metrovoc.phonon.server.ToolSteps.Computer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ToolStepsTest {
    private static List<String> commands(Computer computer, List<String> missing, String packageManager) {
        return ToolSteps.install(computer, missing, packageManager, computer == Computer.MAC).stream().map(ToolSteps.Step::text).toList();
    }

    @Test
    void windowsNeedsOneCommand() {
        assertEquals(List.of("winget install --source winget --skip-dependencies yt-dlp.yt-dlp Gyan.FFmpeg.Essentials DenoLand.Deno"),
            commands(Computer.WINDOWS, AudioTools.TOOLS, ""));
        assertEquals(List.of("winget install --source winget --skip-dependencies Gyan.FFmpeg.Essentials DenoLand.Deno"),
            commands(Computer.WINDOWS, List.of("ffmpeg", "ffprobe", "deno"), ""));
    }

    @Test
    void macSendsPlayersToHomebrewOnlyWithoutIt() {
        assertEquals(List.of("brew install yt-dlp ffmpeg-full deno"), commands(Computer.MAC, AudioTools.TOOLS, "brew"));
        assertEquals(List.of("https://brew.sh", "brew install ffmpeg-full"), commands(Computer.MAC, List.of("ffprobe"), ""));
    }

    @Test
    void intelMacsSkipHomebrew() {
        for (String packageManager : List.of("", "brew")) {
            List<String> commands = ToolSteps.install(Computer.MAC, AudioTools.TOOLS, packageManager, false).stream().map(ToolSteps.Step::text).toList();
            assertEquals(4, commands.size());
            assertTrue(commands.stream().noneMatch(command -> command.contains("brew")));
        }
        assertTrue(ToolSteps.update(Computer.MAC, "/usr/local/Cellar/yt-dlp/2026.12.12/bin/yt-dlp", "brew", false).contains("yt-dlp_macos "));
    }

    @Test
    void linuxCoversEachMissingToolOnce() {
        assertEquals(List.of("sudo pacman -S yt-dlp ffmpeg deno"), commands(Computer.LINUX, AudioTools.TOOLS, "pacman"));
        for (String packageManager : List.of("apt", "dnf", "")) {
            assertEquals(3, commands(Computer.LINUX, AudioTools.TOOLS, packageManager).size());
            assertEquals(1, commands(Computer.LINUX, List.of("deno"), packageManager).size());
        }
    }

    @Test
    void updatesTheWayItWasInstalled() {
        assertEquals("winget upgrade --source winget --skip-dependencies yt-dlp.yt-dlp",
            ToolSteps.update(Computer.WINDOWS, "C:\\Users\\a\\AppData\\Local\\Microsoft\\WinGet\\Packages\\yt-dlp.yt-dlp_x\\yt-dlp.exe", "", false));
        assertEquals("& \"C:\\tools\\yt-dlp.exe\" -U", ToolSteps.update(Computer.WINDOWS, "C:\\tools\\yt-dlp.exe", "", false));
        assertEquals("brew upgrade yt-dlp", ToolSteps.update(Computer.MAC, "/opt/homebrew/Cellar/yt-dlp/2026.12.12/bin/yt-dlp", "brew", true));
        assertEquals("\"/home/a/.local/bin/yt-dlp\" -U", ToolSteps.update(Computer.LINUX, "/home/a/.local/bin/yt-dlp", "apt", false));
        assertTrue(ToolSteps.update(Computer.LINUX, "/usr/bin/yt-dlp", "apt", true).contains("yt-dlp_linux_aarch64 "));
    }

    @Test
    void findsToolsInsideWingetPackages(@TempDir Path packages) throws IOException {
        Path ffmpeg = packages.resolve("Gyan.FFmpeg.Essentials_Microsoft.Winget.Source_8wekyb3d8bbwe/ffmpeg-8.0.1-essentials_build/bin/ffmpeg.exe");
        Path stranger = packages.resolve("Someone.Else_1/deno.exe");
        for (Path file : List.of(ffmpeg, stranger)) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "");
        }
        assertEquals(Optional.of(ffmpeg), AudioTools.inPackages(packages, "ffmpeg.exe"));
        assertEquals(Optional.empty(), AudioTools.inPackages(packages, "deno.exe"));
        assertEquals(Optional.empty(), AudioTools.inPackages(packages.resolve("none"), "deno.exe"));
    }
}
