package com.metrovoc.phonon.server;

import com.metrovoc.phonon.Phonon;
import com.metrovoc.phonon.audio.OggPageScanner;
import com.metrovoc.phonon.config.PhononServerConfig;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

/**
 * Downloads audio with yt-dlp, and converts it to OGG Vorbis with FFmpeg.
 */
public class FFmpegHelper {
    private static final String TITLE_FILE = "title.txt";
    private static final String AUDIO_FILE = "audio.";
    private static final String PROGRESS_MARK = "phonon-progress ";
    private static final long PROGRESS_POLL_MS = 500;

    /**
     * Download any URL using yt-dlp and convert to OGG Vorbis.
     * Supports YouTube, Bilibili, and many other video/audio sites,
     * as well as direct audio URLs.
     *
     * @param url        The source URL to download
     * @param targetFile The destination OGG file path
     */
    public static DownloadResult downloadAndConvert(String url, Path targetFile, IntConsumer progress) {
        Path tempDir = null;
        Process process = null;
        try {
            tempDir = Files.createTempDirectory("phonon_dl_");
            Path log = tempDir.resolve("yt-dlp.log");

            ProcessBuilder pb = new ProcessBuilder(ytDlpArguments(url, tempDir));
            pb.directory(tempDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(log.toFile());

            Phonon.LOGGER.info("Running yt-dlp for: {}", url);
            try {
                process = pb.start();
            } catch (IOException e) {
                Phonon.LOGGER.error("yt-dlp could not run (PATH={})", System.getenv("PATH"), e);
                return DownloadResult.failed(AudioFailure.TOOLS_MISSING);
            }

            boolean finished = waitReportingProgress(process, log, progress);
            if (!finished) {
                process.destroyForcibly();
                Phonon.LOGGER.error("yt-dlp timed out:\n{}", readLog(log));
                return DownloadResult.failed(AudioFailure.TIMEOUT);
            }

            Optional<Path> downloaded = findAudio(tempDir);
            if (process.exitValue() == 0 && downloaded.isPresent()) {
                Files.createDirectories(targetFile.getParent());
                AudioFailure failure = store(downloaded.get(), targetFile);
                return failure == null ? DownloadResult.ok(readTitle(tempDir)) : DownloadResult.failed(failure);
            }

            String output = readLog(log);
            Phonon.LOGGER.error("yt-dlp failed with exit code {}:\n{}", process.exitValue(), output);
            return DownloadResult.failed(AudioFailure.classify(output));
        } catch (Exception e) {
            Phonon.LOGGER.error("yt-dlp failed", e);
            return DownloadResult.failed(AudioFailure.UNKNOWN);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            deleteRecursively(tempDir);
        }
    }

    /** yt-dlp's download percentage, from its log, until it exits or runs out of time. */
    private static boolean waitReportingProgress(Process process, Path log, IntConsumer progress)
        throws InterruptedException, IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(PhononServerConfig.getDownloadReadTimeoutSeconds());
        int last = -1;
        while (System.nanoTime() < deadline) {
            if (process.waitFor(PROGRESS_POLL_MS, TimeUnit.MILLISECONDS)) {
                return true;
            }
            int percent = lastPercent(readLog(log));
            if (percent != last) {
                last = percent;
                progress.accept(percent);
            }
        }
        return false;
    }

    static int lastPercent(String log) {
        int at = log.lastIndexOf(PROGRESS_MARK);
        if (at < 0) {
            return -1;
        }
        int start = at + PROGRESS_MARK.length();
        int end = log.indexOf('\n', start);
        if (end < 0) {
            return -1;
        }
        try {
            String[] parts = log.substring(start, end).trim().split(" ");
            long done = Long.parseLong(parts[0]);
            long total = Long.parseLong(parts[1]);
            return total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
        } catch (RuntimeException unknownSize) {
            return -1;
        }
    }

    private static List<String> ytDlpArguments(String url, Path tempDir) {
        List<String> arguments = new ArrayList<>(List.of(
            AudioTools.command("yt-dlp"),
            "-f", "bestaudio/best",
            "--fixup", "never",             // The conversion doesn't need it
            "--downloader", "native",       // The bundled FFmpeg has no networking
            "-o", AUDIO_FILE + "%(ext)s",
            "--no-playlist",                // Download single video only
            "--max-filesize", PhononServerConfig.getMaxAudioSizeMB() + "M",
            "--newline",
            "--progress-template", "download:" + PROGRESS_MARK + "%(progress.downloaded_bytes)s %(progress.total_bytes,progress.total_bytes_estimate)s",
            "--encoding", "utf-8",
            "--print-to-file", "after_move:title", tempDir.resolve(TITLE_FILE).toString()
        ));
        AudioTools.installed("ffmpeg").ifPresent(ffmpeg ->
            arguments.addAll(List.of("--ffmpeg-location", ffmpeg.getParent().toString())));
        AudioTools.installed("deno").ifPresent(deno ->
            arguments.addAll(List.of("--js-runtimes", "deno:" + deno)));
        arguments.addAll(AudioTools.networkArguments());
        arguments.addAll(List.of("--", url));
        return arguments;
    }

    private static Optional<Path> findAudio(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(path -> path.getFileName().toString().startsWith(AUDIO_FILE)).findFirst();
        }
    }

    private static String readTitle(Path tempDir) throws IOException {
        Path file = tempDir.resolve(TITLE_FILE);
        return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8).strip() : "";
    }

    private static String readLog(Path log) throws IOException {
        return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder())
                .map(Path::toFile)
                .forEach(File::delete);
        } catch (Exception e) {
            // Ignore cleanup errors
        }
    }

    /** Copies OGG Vorbis as it is and converts anything else. Returns the failure, or null on success. */
    public static AudioFailure store(Path source, Path targetFile) throws IOException {
        String name = source.getFileName().toString().toLowerCase(Locale.ROOT);
        if ((name.endsWith(".ogg") || name.endsWith(".oga")) && OggPageScanner.scan(source) != null) {
            if (Files.size(source) > PhononServerConfig.getMaxAudioSizeMB() * 1024L * 1024L) {
                return AudioFailure.TOO_LARGE;
            }
            Files.copy(source, targetFile, StandardCopyOption.REPLACE_EXISTING);
            return null;
        }
        return convertToOgg(source, targetFile);
    }

    private static AudioFailure convertToOgg(Path source, Path targetFile) {
        Path temporary = targetFile.resolveSibling(targetFile.getFileName() + ".part.ogg");
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                AudioTools.command("ffmpeg"),
                "-y", "-v", "error",
                "-i", source.toAbsolutePath().toString(),
                "-vn",
                "-c:a", "libvorbis",
                "-q:a", Integer.toString(PhononServerConfig.getAudioQuality()),
                temporary.toString()
            );
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            try {
                process = pb.start();
            } catch (IOException e) {
                Phonon.LOGGER.error("ffmpeg could not run (PATH={})", System.getenv("PATH"), e);
                return AudioFailure.TOOLS_MISSING;
            }
            if (!process.waitFor(PhononServerConfig.getDownloadReadTimeoutSeconds(), TimeUnit.SECONDS)) {
                return AudioFailure.TIMEOUT;
            }
            if (process.exitValue() != 0) {
                Phonon.LOGGER.error("ffmpeg could not convert {}", source);
                return AudioFailure.INVALID_AUDIO;
            }
            Files.move(temporary, targetFile, StandardCopyOption.REPLACE_EXISTING);
            return null;
        } catch (Exception e) {
            Phonon.LOGGER.error("Failed to convert {}", source, e);
            return AudioFailure.UNKNOWN;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
            }
        }
    }
}
