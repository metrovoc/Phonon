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
                for (ToolSteps.Step step : ToolSteps.install(computer(), missing, packageManager(), arm())) {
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
                    source.sendSystemMessage(line(ToolSteps.Step.run("phonon.tools.guide.update",
                        ToolSteps.update(computer(), realPath(ytDlp.get()), packageManager(), arm()))));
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

    private static ToolSteps.Computer computer() {
        return AudioTools.WINDOWS ? ToolSteps.Computer.WINDOWS : AudioTools.MAC ? ToolSteps.Computer.MAC : ToolSteps.Computer.LINUX;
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

    private static Component line(ToolSteps.Step step) {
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
