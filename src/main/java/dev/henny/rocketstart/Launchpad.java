package dev.henny.rocketstart;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.packs.linkfs.LinkFileSystem;

public final class Launchpad {
    private static final int MAGIC = 0x4c503001;
    private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ENTRIES = 150_000;
    private static final int SHA256_BYTES = 32;
    private static final int SHA1_BYTES = 20;
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern INDEX_NAME = Pattern.compile("[A-Za-z0-9._-]{1,80}");
    private static final Pattern ASSET_HASH = Pattern.compile("[0-9a-f]{40}");
    private static final AtomicReference<Pending> pending = new AtomicReference<>();

    record Entry(String name, String hash) {}
    private record Pending(Path index, Path cache) {}

    private Launchpad() {}

    public static Path tryLoad(Path assets, String indexName) {
        if (!INDEX_NAME.matcher(indexName).matches()) return null;
        Path index = assets.resolve("indexes").resolve(indexName + ".json").toAbsolutePath().normalize();
        Path gameDir = FabricLoader.getInstance().getGameDir();
        String cacheName = "assets-" + HEX.formatHex(digest(index.toString().getBytes(StandardCharsets.UTF_8)), 0, 12) + ".bin";
        Path cache = gameDir.resolve("rocketstart/launchpad").resolve(cacheName);
        try {
            Path readableCache = Files.isRegularFile(cache) ? cache : gameDir.resolve("rocketstar/launchpad").resolve(cacheName);
            if (Files.isRegularFile(readableCache)) {
                byte[] indexHash = digest(readBounded(index));
                List<Entry> entries = decode(readBounded(readableCache), indexHash);
                var builder = LinkFileSystem.builder();
                Path objects = assets.resolve("objects");
                for (Entry entry : entries) {
                    builder.put(List.of(entry.name.split("/")), objects.resolve(entry.hash.substring(0, 2)).resolve(entry.hash));
                }
                Path root = builder.build("index-" + indexName).getPath("/");
                if (!readableCache.equals(cache)) pending.compareAndSet(null, new Pending(index, cache));
                RocketStart.LOGGER.info("[RocketStart] Launchpad-Treffer für Asset-Index {} ({} Einträge)", indexName, entries.size());
                return root;
            }
        } catch (IOException | RuntimeException error) {
            RocketStart.LOGGER.debug("[RocketStart] Launchpad verwendet den Originalindex {}", indexName, error);
        }
        pending.compareAndSet(null, new Pending(index, cache));
        return null;
    }

    static CompletableFuture<Void> writeAfterMenu() {
        Pending job = pending.getAndSet(null);
        if (job == null) return CompletableFuture.completedFuture(null);

        CompletableFuture<Void> finished = new CompletableFuture<>();
        RocketStart.startBackground("RocketStart-Launchpad", () -> {
            try {
                byte[] index = readBounded(job.index);
                List<Entry> entries = parse(index);
                writeAtomically(job.cache, encode(entries, digest(index)));
                RocketStart.LOGGER.info("[RocketStart] Launchpad hat {} Asset-Einträge gespeichert", entries.size());
            } catch (IOException | RuntimeException error) {
                RocketStart.LOGGER.debug("[RocketStart] Launchpad konnte den Asset-Index nicht speichern", error);
            } finally {
                finished.complete(null);
            }
        });
        return finished;
    }

    static List<Entry> parse(byte[] bytes) throws IOException {
        JsonObject root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject objects = root.getAsJsonObject("objects");
        if (objects == null || objects.size() > MAX_ENTRIES) throw new IOException("Unsupported asset index");
        List<Entry> entries = new ArrayList<>(objects.size());
        for (var pair : objects.entrySet()) {
            String name = pair.getKey();
            String hash = pair.getValue().getAsJsonObject().get("hash").getAsString();
            validateName(name);
            if (!ASSET_HASH.matcher(hash).matches()) throw new IOException("Invalid asset hash");
            entries.add(new Entry(name, hash));
        }
        return entries;
    }

    static byte[] encode(List<Entry> entries, byte[] sourceHash) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.write(sourceHash);
            out.writeInt(entries.size());
            for (Entry entry : entries) {
                out.writeUTF(entry.name);
                out.write(HEX.parseHex(entry.hash));
                if (bytes.size() > MAX_FILE_BYTES - Integer.BYTES) throw new IOException("Launchpad index too large");
            }
            byte[] content = bytes.toByteArray();
            out.writeInt(checksum(content, content.length));
        }
        return bytes.toByteArray();
    }

    static List<Entry> decode(byte[] bytes, byte[] sourceHash) throws IOException {
        int bodySize = bytes.length - Integer.BYTES;
        if (bodySize < 2 * Integer.BYTES + SHA256_BYTES ||
                checksum(bytes, bodySize) != ByteBuffer.wrap(bytes, bodySize, Integer.BYTES).getInt()) {
            throw new IOException("Invalid Launchpad checksum");
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, bodySize))) {
            if (in.readInt() != MAGIC || !Arrays.equals(in.readNBytes(SHA256_BYTES), sourceHash)) {
                throw new IOException("Stale Launchpad index");
            }
            int count = in.readInt();
            if (count < 0 || count > MAX_ENTRIES || count > in.available() / (SHA1_BYTES + 2)) {
                throw new IOException("Invalid Launchpad entry count");
            }
            List<Entry> entries = new ArrayList<>(count);
            byte[] hash = new byte[SHA1_BYTES];
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                validateName(name);
                in.readFully(hash);
                entries.add(new Entry(name, HEX.formatHex(hash)));
            }
            if (in.read() != -1) throw new IOException("Trailing Launchpad data");
            return entries;
        }
    }

    private static void validateName(String name) throws IOException {
        if (name.length() > 4096 || name.indexOf('\\') >= 0 || name.indexOf(0) >= 0) {
            throw new IOException("Invalid asset path");
        }
        for (String segment : name.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IOException("Invalid asset path");
            }
        }
    }

    private static int checksum(byte[] bytes, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }

    private static byte[] readBounded(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) throw new IOException("Asset index exceeds size limit");
            return bytes;
        }
    }

    static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void writeAtomically(Path cache, byte[] bytes) throws IOException {
        Files.createDirectories(cache.getParent());
        Path staged = Files.createTempFile(cache.getParent(), "assets-", ".tmp");
        try {
            Files.write(staged, bytes);
            try {
                Files.move(staged, cache, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(staged, cache, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
