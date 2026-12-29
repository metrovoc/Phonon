package com.metrovoc.phonon.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** What to run to install or update the audio tools on each kind of computer. */
final class ToolSteps {
    enum Computer { WINDOWS, MAC, LINUX }

    /** An instruction, with a command to copy or a page to open. */
    record Step(String key, String text, boolean link) {
        static Step run(String key, String command) {
            return new Step(key, command, false);
        }

        static Step open(String key, String url) {
            return new Step(key, url, true);
        }
    }

    private static final String DENO = "curl -fsSL https://deno.land/install.sh | sh";

    private ToolSteps() {}

    static List<Step> install(Computer computer, List<String> missing, String packageManager, boolean arm) {
        boolean ytDlp = missing.contains("yt-dlp");
        boolean ffmpeg = missing.contains("ffmpeg") || missing.contains("ffprobe");
        boolean deno = missing.contains("deno");
        List<Step> steps = new ArrayList<>();
        switch (computer) {
            case WINDOWS -> {
                // yt-dlp's package would bring an FFmpeg that ffmpeg.org doesn't link to, so each is named instead
                steps.add(Step.run("phonon.tools.guide.windows", "winget install --source winget --skip-dependencies"
                    + (ytDlp ? " yt-dlp.yt-dlp" : "") + (ffmpeg ? " Gyan.FFmpeg.Essentials" : "") + (deno ? " DenoLand.Deno" : "")));
            }
            case MAC -> {
                if (!arm) {
                    // Homebrew has no ready-made programs for Intel Macs and compiling them takes far too long
                    if (ffmpeg) {
                        steps.add(Step.open("phonon.tools.guide.mac.ffmpeg", "https://evermeet.cx/ffmpeg/"));
                        steps.add(Step.run("phonon.tools.guide.mac.unzipped", "mkdir -p ~/.local/bin && mv ~/Downloads/ffmpeg"
                            + " ~/Downloads/ffprobe ~/.local/bin && xattr -c ~/.local/bin/ffmpeg ~/.local/bin/ffprobe"));
                    }
                    if (ytDlp) {
                        steps.add(Step.run("phonon.tools.guide.ytdlp", ytDlp("yt-dlp_macos")));
                    }
                    if (deno) {
                        steps.add(Step.run("phonon.tools.guide.deno", DENO));
                    }
                    return steps;
                }
                if (packageManager.isEmpty()) {
                    steps.add(Step.open("phonon.tools.guide.homebrew", "https://brew.sh"));
                }
                steps.add(Step.run("phonon.tools.guide.mac", "brew install" + names(ytDlp, ffmpeg, deno).replace("ffmpeg", "ffmpeg-full")));
            }
            case LINUX -> {
                if (packageManager.equals("pacman") || packageManager.equals("apk")) {
                    steps.add(Step.run("phonon.tools.guide.linux",
                        (packageManager.equals("apk") ? "sudo apk add" : "sudo pacman -S") + names(ytDlp, ffmpeg, deno)));
                    return steps;
                }
                // Other distributions' yt-dlp is often a year old, and few have Deno
                if (ffmpeg) {
                    switch (packageManager) {
                        case "apt" -> steps.add(Step.run("phonon.tools.guide.linux", "sudo apt install ffmpeg"));
                        case "dnf" -> steps.add(Step.run("phonon.tools.guide.linux", "sudo dnf install ffmpeg-free"));
                        default -> steps.add(Step.open("phonon.tools.guide.ffmpeg", "https://ffmpeg.org/download.html#build-linux"));
                    }
                }
                if (ytDlp) {
                    steps.add(Step.run("phonon.tools.guide.ytdlp", linuxYtDlp(arm)));
                }
                if (deno) {
                    steps.add(Step.run("phonon.tools.guide.deno", DENO));
                }
            }
        }
        return steps;
    }

    private static String names(boolean ytDlp, boolean ffmpeg, boolean deno) {
        return (ytDlp ? " yt-dlp" : "") + (ffmpeg ? " ffmpeg" : "") + (deno ? " deno" : "");
    }

    private static String linuxYtDlp(boolean arm) {
        return ytDlp(arm ? "yt-dlp_linux_aarch64" : "yt-dlp_linux");
    }

    private static String ytDlp(String file) {
        return "mkdir -p ~/.local/bin && curl -fLo ~/.local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/"
            + file + " && chmod +x ~/.local/bin/yt-dlp";
    }

    static String update(Computer computer, String ytDlp, String packageManager, boolean arm) {
        String path = ytDlp.toLowerCase(Locale.ROOT);
        if (path.contains("winget")) {
            return "winget upgrade --source winget --skip-dependencies yt-dlp.yt-dlp";
        }
        if (path.contains("/cellar/") || path.contains("homebrew") || path.contains("linuxbrew")) {
            return computer == Computer.MAC && !arm ? ytDlp("yt-dlp_macos") : "brew upgrade yt-dlp";
        }
        if (computer == Computer.LINUX && path.startsWith("/usr/bin/")) {
            return switch (packageManager) {
                case "pacman" -> "sudo pacman -Syu yt-dlp";
                case "apk" -> "sudo apk upgrade yt-dlp";
                default -> linuxYtDlp(arm);
            };
        }
        return (computer == Computer.WINDOWS ? "& " : "") + '"' + ytDlp + "\" -U";
    }
}
