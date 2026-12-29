package com.metrovoc.phonon.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AudioToolManifestTest {
    @Test
    void everySupportedPlatformHasEveryTool() {
        String[][] platforms = {
            {"Mac OS X", "aarch64"}, {"Mac OS X", "x86_64"}, {"Windows 11", "amd64"},
            {"Linux", "amd64"}, {"Linux", "aarch64"}
        };
        for (String[] platform : platforms) {
            List<AudioToolManifest.Asset> assets = AudioToolManifest.forPlatform(platform[0], platform[1]).orElseThrow();
            assertEquals(List.of("yt-dlp", "deno"), assets.stream().map(AudioToolManifest.Asset::tool).toList());
            for (AudioToolManifest.Asset asset : assets) {
                assertTrue(asset.sha256().matches("[0-9a-f]{64}"), asset.url());
                assertTrue(asset.url().startsWith("https://github.com/"), asset.url());
            }
        }
    }

    @Test
    void theJarHasFFmpegForEverySupportedPlatform() {
        for (String platform : List.of("macos-arm64", "macos-x64", "windows-x64", "linux-x64", "linux-arm64")) {
            assertNotNull(AudioTools.class.getResource("/ffmpeg/" + platform), platform);
        }
    }

    @Test
    void unpacksFFmpegOverAnOlderOne(@TempDir Path game) throws Exception {
        Path tools = Files.createDirectories(game.resolve("phonon/tools"));
        String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        Files.writeString(tools.resolve("ffmpeg" + suffix), "old");
        Files.writeString(tools.resolve("ffprobe" + suffix), "old");
        AudioTools.initialize(game);

        assertEquals(tools.toRealPath().resolve("ffmpeg" + suffix), Path.of(AudioTools.command("ffmpeg")).toRealPath());
        assertTrue(AudioTools.version("ffmpeg").matches("n[0-9.]+"), AudioTools.version("ffmpeg"));
        try (var files = Files.list(tools)) {
            assertEquals(List.of("ffmpeg" + suffix), files.map(file -> file.getFileName().toString()).toList());
        }
    }

    @Test
    void unsupportedPlatformsOfferNothing() {
        assertTrue(AudioToolManifest.forPlatform("Windows 11", "aarch64").isEmpty());
        assertTrue(AudioToolManifest.forPlatform("FreeBSD", "amd64").isEmpty());
    }
}
