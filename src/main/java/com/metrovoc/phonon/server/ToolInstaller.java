package com.metrovoc.phonon.server;

import com.metrovoc.phonon.Phonon;
import com.metrovoc.phonon.config.PhononServerConfig;
import com.metrovoc.phonon.server.AudioToolManifest.Asset;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Installs pinned copies of the audio tools into the game folder when an operator accepts, and updates its yt-dlp.
 * CurseForge doesn't let mods download programs, so its jar is built without this class.
 */
public final class ToolInstaller {
    private static final AtomicBoolean busy = new AtomicBoolean();

    private ToolInstaller() {}

    /** {@code /phonon tools install}. */
    public static void install(CommandSourceStack source) {
        if (!busy.compareAndSet(false, true)) {
            source.sendFailure(Component.translatable("phonon.tools.busy"));
            return;
        }
        MinecraftServer server = source.getServer();
        source.sendSystemMessage(Component.translatable("phonon.tools.installing", AddFlow.formatSize(installBytes()))
            .withStyle(ChatFormatting.YELLOW));
        ServerAudioStorage.getInstance().runAsync(() -> {
            String error = null;
            try {
                install(tool -> server.execute(() -> source.sendSystemMessage(
                    Component.translatable("phonon.tools.installing_one", tool).withStyle(ChatFormatting.GRAY))));
            } catch (Exception e) {
                Phonon.LOGGER.error("Failed to install audio tools", e);
                error = e.getMessage();
            }
            String failure = error;
            server.execute(() -> {
                busy.set(false);
                if (failure != null) {
                    source.sendFailure(Component.translatable("phonon.tools.install_failed", failure));
                    return;
                }
                source.sendSystemMessage(Component.translatable("phonon.tools.installed").withStyle(ChatFormatting.GREEN));
                AddFlow.retryAfterInstall();
            });
        });
    }

    /** Whether an update can happen in game: Phonon has its own yt-dlp, or may install one. */
    public static boolean canUpdate() {
        return AudioTools.installed("yt-dlp").isPresent() || canInstall();
    }

    /** Updates yt-dlp, or installs Phonon's own if it's only on the system, then reports success on the server thread. */
    public static void update(CommandSourceStack source, Consumer<Boolean> done) {
        MinecraftServer server = source.getServer();
        if (!busy.compareAndSet(false, true)) {
            source.sendFailure(Component.translatable("phonon.tools.busy"));
            done.accept(false);
            return;
        }
        source.sendSystemMessage(Component.translatable("phonon.tools.updating").withStyle(ChatFormatting.YELLOW));
        ServerAudioStorage.getInstance().runAsync(() -> {
            boolean updated;
            try {
                updated = updateYtDlp();
            } catch (Exception e) {
                Phonon.LOGGER.error("Failed to update yt-dlp", e);
                updated = false;
            }
            busy.set(false);
            boolean success = updated;
            server.execute(() -> {
                if (success) {
                    source.sendSystemMessage(Component.translatable("phonon.tools.updated").withStyle(ChatFormatting.GREEN));
                } else {
                    source.sendFailure(Component.translatable("phonon.tools.update_failed"));
                }
                done.accept(success);
            });
        });
    }

    /** At server start, only for owners who turned this on. */
    public static void autoUpdate() {
        if (!PhononServerConfig.getAutoUpdateYtDlp() || AudioTools.installed("yt-dlp").isEmpty()) {
            return;
        }
        ServerAudioStorage.getInstance().runAsync(() -> {
            if (ToolsFlow.ytDlpAge() >= ToolsFlow.STALE_DAYS) {
                try {
                    Phonon.LOGGER.info("autoUpdateYtDlp: {}", updateYtDlp() ? "updated yt-dlp" : "couldn't update yt-dlp");
                } catch (Exception e) {
                    Phonon.LOGGER.warn("autoUpdateYtDlp failed", e);
                }
            }
        });
    }

    private static Optional<List<Asset>> assets() {
        return AudioToolManifest.forPlatform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    public static boolean canInstall() {
        return PhononServerConfig.getAllowToolInstall() && assets().isPresent();
    }

    /** Download size of everything not yet installed. */
    public static long installBytes() {
        return assets().orElse(List.of()).stream()
            .filter(asset -> AudioTools.installed(asset.tool()).isEmpty())
            .mapToLong(Asset::bytes)
            .sum();
    }

    /** Blocking. Reports each tool's name as it starts. */
    private static void install(Consumer<String> progress) throws IOException {
        List<Asset> assets = assets().orElseThrow(() -> new IOException("No tool builds for this platform"));
        Files.createDirectories(AudioTools.folder());
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        for (Asset asset : assets) {
            if (AudioTools.installed(asset.tool()).isEmpty()) {
                progress.accept(asset.tool());
                installAsset(client, asset);
            }
        }
    }

    private static void installAsset(HttpClient client, Asset asset) throws IOException {
        Path download = AudioTools.folder().resolve(asset.tool() + ".download");
        Path unpacked = AudioTools.folder().resolve(asset.tool() + ".part");
        try {
            fetch(client, asset, download);
            unpack(download, unpacked, asset);
            if (!AudioTools.WINDOWS && !unpacked.toFile().setExecutable(true)) {
                throw new IOException("Could not make " + asset.tool() + " executable");
            }
            Path target = AudioTools.folder().resolve(AudioTools.fileName(asset.tool()));
            try {
                Files.move(unpacked, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(unpacked, target, StandardCopyOption.REPLACE_EXISTING);
            }
            Phonon.LOGGER.info("Installed {} from {}", asset.tool(), asset.url());
        } finally {
            Files.deleteIfExists(download);
            Files.deleteIfExists(unpacked);
        }
    }

    private static void fetch(HttpClient client, Asset asset, Path destination) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(asset.url())).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + asset.tool(), e);
        }
        MessageDigest digest = sha256();
        try (InputStream input = new DigestInputStream(response.body(), digest)) {
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " for " + asset.url());
            }
            Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!actual.equals(asset.sha256())) {
            throw new IOException("Checksum mismatch for " + asset.tool() + ": " + actual);
        }
    }

    private static void unpack(Path download, Path destination, Asset asset) throws IOException {
        switch (asset.packaging()) {
            case RAW -> Files.copy(download, destination, StandardCopyOption.REPLACE_EXISTING);
            case GZIP -> {
                try (InputStream input = new GZIPInputStream(Files.newInputStream(download))) {
                    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            case ZIP -> unzipTool(download, destination, AudioTools.fileName(asset.tool()));
        }
    }

    private static void unzipTool(Path zip, Path destination, String entryName) throws IOException {
        try (ZipInputStream input = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
                if (entry.getName().equals(entryName)) {
                    try (OutputStream output = Files.newOutputStream(destination)) {
                        input.transferTo(output);
                    }
                    return;
                }
            }
        }
        throw new IOException(entryName + " not found in " + zip.getFileName());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Blocking. Installs Phonon's own yt-dlp, which then takes over from any copy on the system. */
    private static void installYtDlp() throws IOException {
        List<Asset> assets = assets().orElseThrow(() -> new IOException("No tool builds for this platform"));
        Files.createDirectories(AudioTools.folder());
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        for (Asset asset : assets) {
            if (asset.tool().equals("yt-dlp")) {
                installAsset(client, asset);
            }
        }
    }

    /** Blocking. Lets the installed yt-dlp update itself, since video sites change faster than mod releases. */
    private static boolean updateYtDlp() throws IOException, InterruptedException {
        if (AudioTools.installed("yt-dlp").isEmpty()) {
            installYtDlp();
        }
        Path ytDlp = AudioTools.installed("yt-dlp").orElseThrow(() -> new IOException("yt-dlp couldn't be installed"));
        String output = AudioTools.run(300, ytDlp.toString(), "--update-to", "stable");
        Phonon.LOGGER.info("yt-dlp update:\n{}", output);
        return output != null;
    }
}
