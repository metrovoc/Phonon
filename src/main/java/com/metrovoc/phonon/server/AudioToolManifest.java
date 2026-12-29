package com.metrovoc.phonon.server;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Pinned audio tool downloads per platform, verified against these checksums before use. */
final class AudioToolManifest {
    enum Packaging { RAW, ZIP }

    record Asset(String tool, String url, String sha256, long bytes, Packaging packaging) {}

    private static final String YT_DLP = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.10.26/";
    private static final String DENO = "https://github.com/denoland/deno/releases/download/v2.9.8/";

    private static final List<Asset> MAC_ARM = List.of(
        new Asset("yt-dlp", YT_DLP + "yt-dlp_macos",
            "0f922c15ccc0b83eefa1c8bc9104e434318c4bf16e408e1ee93b7745a6efe0aa", 37_466_304, Packaging.RAW),
        new Asset("deno", DENO + "deno-aarch64-apple-darwin.zip",
            "9f0bf660393da2eaff044cdc7444cb08c73f235849b61d224d825a194ce7c98e", 38_770_795, Packaging.ZIP));

    private static final List<Asset> MAC_X64 = List.of(
        new Asset("yt-dlp", YT_DLP + "yt-dlp_macos",
            "0f922c15ccc0b83eefa1c8bc9104e434318c4bf16e408e1ee93b7745a6efe0aa", 37_466_304, Packaging.RAW),
        new Asset("deno", DENO + "deno-x86_64-apple-darwin.zip",
            "4b2f5edd2639b7470f034238b321d7002d8dfb4726d8558f52c17afac370eb2c", 42_797_031, Packaging.ZIP));

    private static final List<Asset> WINDOWS_X64 = List.of(
        new Asset("yt-dlp", YT_DLP + "yt-dlp.exe",
            "f5389d3698ecde4ef06f4e6b1ce0294fe9ac1396228c8990b8d3416d6d177a7d", 23_575_744, Packaging.RAW),
        new Asset("deno", DENO + "deno-x86_64-pc-windows-msvc.zip",
            "cba84b26e0df5ae7f74fc66b86a95b866872a86292ebd84fa1e959927edd93bf", 42_917_472, Packaging.ZIP));

    private static final List<Asset> LINUX_X64 = List.of(
        new Asset("yt-dlp", YT_DLP + "yt-dlp_linux",
            "767ba9dce7052aa196f8b12652f433d76de128ba168966fa84b6394d5e6c6795", 41_166_968, Packaging.RAW),
        new Asset("deno", DENO + "deno-x86_64-unknown-linux-gnu.zip",
            "e890975bc2549807bbcc0b584ffafda72cc7c93349dd99c80483dd784f6c4609", 41_963_064, Packaging.ZIP));

    private static final List<Asset> LINUX_ARM = List.of(
        new Asset("yt-dlp", YT_DLP + "yt-dlp_linux_aarch64",
            "e87e9533e89fe5889abaa21f5114dfe7756d6aa6219b83551add04d48b18e483", 40_789_792, Packaging.RAW),
        new Asset("deno", DENO + "deno-aarch64-unknown-linux-gnu.zip",
            "d49596c20b9788cf8f5d8ddf644103d4bde56ed239753f0bdb92ba9361d51905", 40_120_596, Packaging.ZIP));

    private AudioToolManifest() {}

    private static final Map<String, List<Asset>> ASSETS = Map.of(
        "macos-arm64", MAC_ARM, "macos-x64", MAC_X64, "windows-x64", WINDOWS_X64,
        "linux-x64", LINUX_X64, "linux-arm64", LINUX_ARM);

    /** The name of this computer's builds, which is also the bundled FFmpeg's file name. */
    static Optional<String> platform(String osName, String osArch) {
        String os = osName.toLowerCase(Locale.ROOT);
        boolean mac = os.contains("mac") || os.contains("darwin");
        String system = mac ? "macos" : os.contains("win") ? "windows" : os.contains("linux") ? "linux" : null;
        String arch = switch (osArch.toLowerCase(Locale.ROOT)) {
            case "aarch64", "arm64" -> "arm64";
            case "amd64", "x86_64" -> "x64";
            default -> null;
        };
        String name = system + "-" + arch;
        return ASSETS.containsKey(name) ? Optional.of(name) : Optional.empty();
    }

    static Optional<List<Asset>> forPlatform(String osName, String osArch) {
        return platform(osName, osArch).map(ASSETS::get);
    }
}
