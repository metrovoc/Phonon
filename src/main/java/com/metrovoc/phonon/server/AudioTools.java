package com.metrovoc.phonon.server;

import com.metrovoc.phonon.Phonon;
import com.metrovoc.phonon.config.PhononServerConfig;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Finds yt-dlp, FFmpeg and Deno, in Phonon's own folder or wherever this computer keeps them. */
public final class AudioTools {
    public static final List<String> TOOLS = List.of("yt-dlp", "ffmpeg", "ffprobe", "deno");
    private static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    static final boolean MAC = OS.contains("mac") || OS.contains("darwin");
    static final boolean WINDOWS = !MAC && OS.contains("win");

    public enum Source { INSTALLED, SYSTEM, MISSING }

    public record Status(String tool, Source source) {}

    private static Path toolsDir;

    private AudioTools() {}

    public static void initialize(Path gameDir) {
        toolsDir = gameDir.toAbsolutePath().normalize().resolve("phonon").resolve("tools");
    }

    /** Where Phonon keeps its own copies, and where owners may put theirs. */
    static Path folder() {
        return toolsDir;
    }

    /** What to run for a tool: a path if it was found, or its bare name. */
    public static String command(String tool) {
        return find(tool).map(Path::toString).orElse(tool);
    }

    public static Optional<Path> installed(String tool) {
        if (toolsDir == null) {
            return Optional.empty();
        }
        Path path = toolsDir.resolve(fileName(tool));
        return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
    }

    /** Phonon's own copy, or else the system's. */
    public static Optional<Path> find(String tool) {
        return installed(tool)
            .or(() -> in(preferredFolders(), tool))
            .or(() -> in(pathFolders(), tool))
            .or(() -> in(packageFolders(), tool))
            .or(() -> wingetPackage(tool));
    }

    /** A tool yt-dlp wouldn't find by itself, because it isn't on PATH. */
    public static Optional<Path> outsidePath(String tool) {
        return find(tool).filter(path -> !pathFolders().contains(path.getParent()));
    }

    public static List<Status> status() {
        List<Status> statuses = new ArrayList<>();
        for (String tool : TOOLS) {
            Source source = installed(tool).isPresent() ? Source.INSTALLED
                : find(tool).isPresent() ? Source.SYSTEM
                : Source.MISSING;
            statuses.add(new Status(tool, source));
        }
        return statuses;
    }

    private static Optional<Path> in(List<Path> folders, String tool) {
        return folders.stream().map(folder -> folder.resolve(fileName(tool))).filter(Files::isExecutable).findFirst();
    }

    private static List<Path> pathFolders() {
        String path = System.getenv("PATH");
        List<Path> folders = new ArrayList<>();
        for (String folder : path == null ? new String[0] : path.split(File.pathSeparator)) {
            try {
                if (!folder.isBlank()) {
                    folders.add(Path.of(folder));
                }
            } catch (InvalidPathException ignored) {
            }
        }
        return folders;
    }

    /**
     * Copies to prefer over PATH's: where yt-dlp's and Deno's own instructions put them, which are newer than a
     * distribution's, and Homebrew's ffmpeg-full, since its plain ffmpeg can't write Vorbis.
     */
    private static List<Path> preferredFolders() {
        Path home = Path.of(System.getProperty("user.home", ""));
        return List.of(home.resolve(".local/bin"), home.resolve(".deno/bin"),
            Path.of("/opt/homebrew/opt/ffmpeg-full/bin"), Path.of("/usr/local/opt/ffmpeg-full/bin"));
    }

    /** Package managers' folders. A game started from a launcher often lacks them on PATH, as does one already running. */
    private static List<Path> packageFolders() {
        if (!WINDOWS) {
            return List.of(Path.of("/opt/homebrew/bin"), Path.of("/usr/local/bin"), Path.of("/opt/local/bin"),
                Path.of("/home/linuxbrew/.linuxbrew/bin"));
        }
        List<Path> folders = new ArrayList<>();
        winget("LOCALAPPDATA", "Microsoft\\WinGet\\Links").ifPresent(folders::add);
        winget("ProgramFiles", "WinGet\\Links").ifPresent(folders::add);
        return folders;
    }

    private static Optional<Path> winget(String variable, String folder) {
        return Optional.ofNullable(System.getenv(variable)).map(root -> Path.of(root, folder));
    }

    /** winget only links programs when Windows lets it, and otherwise leaves them in their packages. */
    private static Optional<Path> wingetPackage(String tool) {
        if (!WINDOWS) {
            return Optional.empty();
        }
        for (Optional<Path> packages : List.of(winget("LOCALAPPDATA", "Microsoft\\WinGet\\Packages"), winget("ProgramFiles", "WinGet\\Packages"))) {
            Optional<Path> found = packages.flatMap(folder -> inPackages(folder, fileName(tool)));
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /** Looks only in the packages of the tools' publishers, where FFmpeg sits two folders down. */
    static Optional<Path> inPackages(Path packages, String file) {
        List<Path> ours = new ArrayList<>();
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(packages, "{yt-dlp,Gyan,DenoLand}.*")) {
            folders.forEach(ours::add);
        } catch (IOException e) {
            return Optional.empty();
        }
        for (Path folder : ours) {
            try (Stream<Path> files = Files.find(folder, 3, (path, attributes) -> attributes.isRegularFile() && path.endsWith(file))) {
                Optional<Path> found = files.findFirst();
                if (found.isPresent()) {
                    return found;
                }
            } catch (IOException | UncheckedIOException e) {
                Phonon.LOGGER.debug("Could not look in {}", folder, e);
            }
        }
        return Optional.empty();
    }

    static String fileName(String tool) {
        return WINDOWS ? tool + ".exe" : tool;
    }

    /** The server's proxy and cookies settings, as yt-dlp arguments. */
    public static List<String> networkArguments() {
        List<String> arguments = new ArrayList<>();
        String proxy = PhononServerConfig.getDownloadProxy().strip();
        if (!proxy.isEmpty()) {
            arguments.addAll(List.of("--proxy", proxy));
        }
        //? if !curseforge {
        String cookies = PhononServerConfig.getCookiesFile().strip();
        if (!cookies.isEmpty()) {
            // Downloads run in a temporary folder, so a relative path has to be pinned to the server's
            arguments.addAll(List.of("--cookies", Path.of(cookies).toAbsolutePath().toString()));
        }
        //?}
        return arguments;
    }

    /** Blocking. A command's output, or null if it failed or ran out of time. */
    static String run(int timeoutSeconds, String... command) throws InterruptedException {
        Path output = null;
        Process process = null;
        try {
            output = Files.createTempFile("phonon_tool_", ".txt");
            process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                return null;
            }
            String text = Files.readString(output, StandardCharsets.UTF_8);
            return process.exitValue() == 0 ? text : null;
        } catch (IOException e) {
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (output != null) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException e) {
                    Phonon.LOGGER.debug("Could not delete {}", output, e);
                }
            }
        }
    }

    /** Blocking. What a tool reports as its version, or null if it can't be run or, for FFmpeg, can't write Vorbis. */
    public static String version(String tool) {
        String flag = tool.equals("ffmpeg") || tool.equals("ffprobe") ? "-version" : "--version";
        try {
            String output = run(20, command(tool), flag);
            if (tool.equals("ffmpeg") && output != null && !output.contains("--enable-libvorbis")) {
                return null;
            }
            return output == null || output.isBlank() ? null : shortVersion(tool, output.lines().findFirst().orElse(""));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** "ffmpeg version 6.1.1 Copyright..." and "deno 2.9.8 (...)" down to the number. */
    static String shortVersion(String tool, String line) {
        String[] words = line.strip().split("\\s+");
        return switch (tool) {
            case "ffmpeg", "ffprobe" -> words.length > 2 ? words[2] : line.strip();
            case "deno" -> words.length > 1 ? words[1] : line.strip();
            default -> words[0];
        };
    }

    /** yt-dlp versions are release dates. Days since this one, or -1 if it isn't one. */
    public static long ageInDays(String ytDlpVersion, LocalDate today) {
        String[] parts = ytDlpVersion == null ? new String[0] : ytDlpVersion.split("\\.");
        if (parts.length < 3) {
            return -1;
        }
        try {
            return ChronoUnit.DAYS.between(LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])), today);
        } catch (RuntimeException notADate) {
            return -1;
        }
    }
}
