package com.metrovoc.phonon.server;

import com.metrovoc.phonon.server.ToolGuide.Computer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ToolGuideTest {
    private static List<String> commands(Computer computer, List<String> missing, String packageManager) {
        return ToolGuide.steps(computer, missing, packageManager, false).stream().map(ToolGuide.Step::text).toList();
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
            ToolGuide.updateCommand(Computer.WINDOWS, "C:\\Users\\a\\AppData\\Local\\Microsoft\\WinGet\\Packages\\yt-dlp.yt-dlp_x\\yt-dlp.exe", "", false));
        assertEquals("& \"C:\\tools\\yt-dlp.exe\" -U", ToolGuide.updateCommand(Computer.WINDOWS, "C:\\tools\\yt-dlp.exe", "", false));
        assertEquals("brew upgrade yt-dlp", ToolGuide.updateCommand(Computer.MAC, "/usr/local/Cellar/yt-dlp/2026.12.12/bin/yt-dlp", "brew", false));
        assertEquals("\"/home/a/.local/bin/yt-dlp\" -U", ToolGuide.updateCommand(Computer.LINUX, "/home/a/.local/bin/yt-dlp", "apt", false));
        assertTrue(ToolGuide.updateCommand(Computer.LINUX, "/usr/bin/yt-dlp", "apt", true).contains("yt-dlp_linux_aarch64 "));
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
