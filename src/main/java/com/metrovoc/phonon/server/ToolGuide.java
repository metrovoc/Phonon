package com.metrovoc.phonon.server;

import com.metrovoc.phonon.Phonon;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Walks an operator through installing the audio tools themselves, then carries on by itself once they're there.
 * Nothing here downloads or runs an installer.
 */
public final class ToolGuide {
    private static final int CHECK_SECONDS = 3;
    private static final int RECHECK_SECONDS = 15;
    private static final Duration GIVE_UP_AFTER = Duration.ofMinutes(30);
    /** Counts up with each guide shown, so only the newest one is being watched. */
    private static final AtomicInteger watch = new AtomicInteger();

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

    private ToolGuide() {}

    /** The steps for whatever is missing, or that the tools are ready. */
    public static void show(CommandSourceStack source) {
        int current = watch.incrementAndGet();
        MinecraftServer server = source.getServer();
        ServerAudioStorage.getInstance().runAsync(() -> {
            List<String> missing = AudioTools.TOOLS.stream().filter(tool -> AudioTools.version(tool) == null).toList();
            server.execute(() -> {
                if (missing.isEmpty()) {
                    ready(source);
                    return;
                }
                source.sendSystemMessage(Component.translatable("phonon.tools.guide.intro").withStyle(ChatFormatting.YELLOW));
                for (Step step : steps(computer(), missing, packageManager(), arm())) {
                    source.sendSystemMessage(line(step));
                }
                source.sendSystemMessage(Component.translatable("phonon.tools.guide.folder",
                    copyable(AudioTools.folder().toString())).withStyle(ChatFormatting.GRAY));
                source.sendSystemMessage(Component.translatable("phonon.tools.guide.waiting").withStyle(ChatFormatting.GRAY));
                waitForTools(source, current, CHECK_SECONDS, Instant.now().plus(GIVE_UP_AFTER));
            });
        });
    }

    /** How to update yt-dlp, which depends on where it came from. */
    public static void showUpdate(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        ServerAudioStorage.getInstance().runAsync(() -> {
            Optional<Path> ytDlp = AudioTools.find("yt-dlp");
            server.execute(() -> {
                if (ytDlp.isEmpty()) {
                    show(source);
                } else {
                    source.sendSystemMessage(line(Step.run("phonon.tools.guide.update",
                        updateCommand(computer(), realPath(ytDlp.get()), packageManager(), arm()))));
                }
            });
        });
    }

    public static void stopWatching() {
        watch.incrementAndGet();
    }

    /** Looks for the files every few seconds, and only runs them once they're all there. */
    private static void waitForTools(CommandSourceStack source, int current, int seconds, Instant until) {
        if (Instant.now().isAfter(until)) {
            return;
        }
        MinecraftServer server = source.getServer();
        Executor later = CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS);
        CompletableFuture.runAsync(() -> {
            if (watch.get() != current) {
                return;
            }
            boolean present = AudioTools.TOOLS.stream().allMatch(tool -> AudioTools.find(tool).isPresent());
            boolean working = present && AudioTools.TOOLS.stream().allMatch(tool -> AudioTools.version(tool) != null);
            server.execute(() -> {
                if (watch.get() != current) {
                    return;
                }
                if (working) {
                    ready(source);
                } else {
                    waitForTools(source, current, present ? RECHECK_SECONDS : CHECK_SECONDS, until);
                }
            });
        }, later).exceptionally(e -> {
            Phonon.LOGGER.warn("Stopped looking for the audio tools", e);
            return null;
        });
    }

    private static void ready(CommandSourceStack source) {
        stopWatching();
        source.sendSystemMessage(Component.translatable("phonon.tools.installed").withStyle(ChatFormatting.GREEN));
        AddFlow.retryAfterInstall();
    }

    static List<Step> steps(Computer computer, List<String> missing, String packageManager, boolean arm) {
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
                    steps.add(Step.run("phonon.tools.guide.deno", "curl -fsSL https://deno.land/install.sh | sh"));
                }
            }
        }
        return steps;
    }

    private static String names(boolean ytDlp, boolean ffmpeg, boolean deno) {
        return (ytDlp ? " yt-dlp" : "") + (ffmpeg ? " ffmpeg" : "") + (deno ? " deno" : "");
    }

    private static String linuxYtDlp(boolean arm) {
        return "mkdir -p ~/.local/bin && curl -fLo ~/.local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux"
            + (arm ? "_aarch64" : "") + " && chmod +x ~/.local/bin/yt-dlp";
    }

    static String updateCommand(Computer computer, String ytDlp, String packageManager, boolean arm) {
        String path = ytDlp.toLowerCase(Locale.ROOT);
        if (path.contains("winget")) {
            return "winget upgrade --source winget --skip-dependencies yt-dlp.yt-dlp";
        }
        if (path.contains("/cellar/") || path.contains("homebrew") || path.contains("linuxbrew")) {
            return "brew upgrade yt-dlp";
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

    private static Computer computer() {
        return AudioTools.WINDOWS ? Computer.WINDOWS : AudioTools.MAC ? Computer.MAC : Computer.LINUX;
    }

    private static boolean arm() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return arch.equals("aarch64") || arch.equals("arm64");
    }

    private static String packageManager() {
        List<String> known = AudioTools.MAC ? List.of("/opt/homebrew/bin/brew", "/usr/local/bin/brew")
            : AudioTools.WINDOWS ? List.of()
            : List.of("/usr/bin/pacman", "/sbin/apk", "/usr/bin/apt", "/usr/bin/dnf");
        return known.stream().map(Path::of).filter(Files::isExecutable).findFirst()
            .map(path -> path.getFileName().toString()).orElse("");
    }

    /** Package managers put links on PATH, and what they point to tells which one it was. */
    private static String realPath(Path path) {
        try {
            return path.toRealPath().toString();
        } catch (IOException e) {
            return path.toString();
        }
    }

    private static Component line(Step step) {
        return Component.translatable(step.key(), step.link() ? link(step.text()) : copyable(step.text()));
    }

    private static MutableComponent copyable(String text) {
        Component hint = Component.translatable("chat.copy.click");
        return Component.literal(text).withStyle(style -> style.withColor(ChatFormatting.GREEN)
            //? if >=1.21.5 {
            .withClickEvent(new ClickEvent.CopyToClipboard(text))
            .withHoverEvent(new HoverEvent.ShowText(hint)));
            //?} else {
            /*.withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hint)));
            *///?}
    }

    private static MutableComponent link(String url) {
        return Component.literal(url).withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
            //? if >=1.21.5 {
            .withClickEvent(new ClickEvent.OpenUrl(URI.create(url))));
            //?} else
            /*.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url)));*/
    }
}
