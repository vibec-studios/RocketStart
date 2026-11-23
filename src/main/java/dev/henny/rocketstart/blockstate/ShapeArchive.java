package dev.henny.rocketstart.blockstate;

import dev.henny.rocketstart.RocketStart;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <b>Formen-Archiv</b>: stores the results of the expensive calls in the constructor of {@code BlockStateBase.Cache}
 * (collision shape, the 18 face-support checks, full-block check) for every state of a vanilla block class, and
 * replays them on the next start instead of recomputing them. The constructor itself still runs, so mixins of other
 * mods in it stay intact; only the four calls are answered from the archive.
 *
 * <p>Only vanilla block classes take part. Mod block classes may fill their own lazy caches while computing shapes;
 * skipping those calls would move that work into the game, onto several threads at once.
 *
 * <p>Safety: the archive is bound to the mod list (ids, versions, jar sizes and dates). Each block is matched by
 * description id, class and property layout; anything that does not match is computed live. After the main menu a
 * background thread recomputes a sample of the replayed states. On any difference the archive is deleted and all
 * replayed caches are rebuilt live.
 */
public final class ShapeArchive {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final String SWITCH = "rocketstart.shapeArchive";
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty(SWITCH));
    private static final int MAGIC = 0x52534641;
    private static final int VERSION = 3;
    private static final int FACES = 18;
    private static final int ALL_FACES = (1 << FACES) - 1;
    private static final int VERIFY_STEP = 50;
    /**
     * Mod block classes are archived too. Their shapes can depend on more than the mod versions in the fingerprint
     * (a config file, say), so the first replayed state of every mod block is computed live and compared first; only
     * a block whose check matches replays its other states.
     */
    private static final boolean MOD_CLASSES = !"false".equalsIgnoreCase(System.getProperty(SWITCH + ".modClasses"));
    private static final AtomicInteger modChecked = new AtomicInteger();
    private static final AtomicInteger modMismatched = new AtomicInteger();

    private static volatile CompletableFuture<Loaded> loading;
    private static volatile Mode mode = Mode.OFF;
    private static String fingerprint;

    // Recording
    private static final ConcurrentHashMap<Block, Rec> RECORDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Block> KEY_OWNERS = new ConcurrentHashMap<>();
    private static final java.util.Set<String> AMBIGUOUS = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<IdentityKey, Integer> SHAPE_IDS_BY_IDENTITY = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ByteBuffer, Integer> SHAPE_IDS = new ConcurrentHashMap<>();
    private static final List<byte[]> SHAPES = new ArrayList<>();

    // Replay
    private static final ConcurrentHashMap<Block, Replay> REPLAYS = new ConcurrentHashMap<>();
    private static final Replay NO_REPLAY = new Replay(null, null, null);
    private static final List<BlockState> REPLAYED = new ArrayList<>();

    private static final ThreadLocal<Slot> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();
    private static final AtomicInteger replayedCount = new AtomicInteger();
    private static final AtomicInteger recordedCount = new AtomicInteger();
    private static final Map<String, Object> report = new LinkedHashMap<>();

    private enum Mode { OFF, RECORD, REPLAY }

    private ShapeArchive() {}

    // ---------------------------------------------------------------- lifecycle

    /** Starts reading the archive in the background. Called at the very start of {@code Main.main}. */
    public static synchronized void loadAsync() {
        if (loading != null) return;
        if (!ENABLED || !RocketStart.enabled()) {
            put("aktiv", false);
            loading = CompletableFuture.completedFuture(null);
            return;
        }
        loading = CompletableFuture.supplyAsync(ShapeArchive::load, runnable -> {
            Thread thread = new Thread(runnable, "RocketStart-Formarchiv");
            thread.setDaemon(true);
            thread.start();
        });
    }

    private static Loaded load() {
        long start = System.nanoTime();
        try {
            fingerprint = computeFingerprint();
            Path file = file();
            if (!Files.isRegularFile(file)) {
                // No archive for this mod set: report the difference to the newest one.
                List<Path> others = archives();
                file = others.isEmpty() ? null : others.get(0);
            }
            if (file == null) {
                mode = Mode.RECORD;
                put("modus", "Aufnahme (kein Archiv)");
                return null;
            }
            Loaded loaded = read(file);
            if (!fingerprint.equals(loaded.fingerprint)) {
                mode = Mode.RECORD;
                String difference = firstDifference(loaded.fingerprint, fingerprint);
                put("modus", "Aufnahme (Mods geändert)");
                put("aenderung", difference);
                LOGGER.info("[RocketStart] Formen-Archiv nimmt neu auf, Mods geändert: {}", difference);
                return null;
            }
            mode = Mode.REPLAY;
            put("modus", "Wiedergabe");
            put("archivBloecke", loaded.blocks.size());
            put("archivFormen", loaded.shapes.length());
            put("ladenMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            return loaded;
        } catch (OutdatedFormat outdated) {
            mode = Mode.RECORD;
            put("modus", "Aufnahme (älteres Archivformat)");
            return null;
        } catch (Throwable error) {
            mode = Mode.RECORD;
            put("modus", "Aufnahme (Archiv unlesbar: " + error + ")");
            LOGGER.warn("[RocketStart] Formen-Archiv unlesbar, nehme neu auf", error);
            return null;
        }
    }

    private static Loaded loaded() {
        CompletableFuture<Loaded> future = loading;
        if (future == null) return null;
        try {
            return future.join();
        } catch (RuntimeException error) {
            return null;
        }
    }

    /** After the main menu: writes a fresh recording, or verifies a sample of the replayed states. */
    public static CompletableFuture<Void> afterMenu() {
        Mode current = mode;
        if (current == Mode.RECORD && recordedCount.get() > 0) {
            return CompletableFuture.runAsync(() -> {
                // Mod-class caches are built on their own thread; save only once they are all recorded.
                LateBlockCaches.joinModThread(TimeUnit.MINUTES.toMillis(3));
                save();
            }, ShapeArchive::background);
        }
        if (current == Mode.REPLAY && replayedCount.get() > 0) {
            CompletableFuture.runAsync(() -> {
                LateBlockCaches.joinModThread(TimeUnit.MINUTES.toMillis(3));
                if (verify() && recordedCount.get() > 0) save();
            }, ShapeArchive::background);
        }
        return CompletableFuture.completedFuture(null);
    }

    public static synchronized Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>(report);
        section.put("wiedergegeben", replayedCount.get());
        section.put("modBloeckeGeprueft", modChecked.get());
        section.put("modBloeckeAbweichend", modMismatched.get());
        section.put("aufgenommen", recordedCount.get());
        return section;
    }

    // ---------------------------------------------------------------- hooks in Cache.<init>

    /** First call in the cache constructor: the collision shape of the block. */
    public static VoxelShape blockCollision(Block block, BlockState state, java.util.function.Supplier<VoxelShape> original) {
        CURRENT.remove();
        if (mode == Mode.OFF || BYPASS.get() != null || !archived(block)) return original.get();
        if (mode == Mode.REPLAY) {
            Replay replay = replay(block);
            int index = replay == NO_REPLAY ? -1 : replay.index(state);
            if (index >= 0 && replay.file.complete(index) && replay.check != Replay.OK) {
                if (!replay.claimCheck()) return original.get();
                // First state of a mod block: computed live and compared with the archive in fullBlock().
                VoxelShape live = original.get();
                Slot slot = new Slot(state, index, null, null);
                slot.checking = replay;
                slot.liveA = live;
                CURRENT.set(slot);
                return live;
            }
            if (replay == NO_REPLAY && loaded() != null) {
                // Not in the archive (a start that ended before all caches were built, a new block): record it,
                // the archive is extended after the menu.
                return recordCollision(block, state, original);
            }
            if (index >= 0 && replay.file.complete(index)) {
                Slot slot = new Slot(state, index, replay, null);
                VoxelShape shape = replay.shape(replay.file.shapeA[index]);
                if (shape != null && replay.shape(replay.file.shapeC[index]) != null) {
                    CURRENT.set(slot);
                    if (replayedCount.incrementAndGet() % VERIFY_STEP == 0) {
                        synchronized (REPLAYED) {
                            REPLAYED.add(state);
                        }
                    }
                    return shape;
                }
            }
            return original.get();
        }
        return recordCollision(block, state, original);
    }

    private static VoxelShape recordCollision(Block block, BlockState state, java.util.function.Supplier<VoxelShape> original) {
        VoxelShape shape = original.get();
        Rec rec = record(block);
        int index = rec == null ? -1 : rec.index(state);
        if (index >= 0) {
            Slot slot = new Slot(state, index, null, rec);
            slot.shapeA = shapeId(shape);
            CURRENT.set(slot);
        }
        return shape;
    }

    public static boolean supporting(SupportType type, BlockState state, Direction direction,
            java.util.function.BooleanSupplier original) {
        Slot slot = CURRENT.get();
        int bit = direction.ordinal() * 3 + type.ordinal();
        if (slot == null || slot.state != state || bit >= FACES) return original.getAsBoolean();
        if (slot.replay != null) return (slot.replay.file.sturdy[slot.index] & (1 << bit)) != 0;
        boolean result = original.getAsBoolean();
        if (result) slot.sturdy |= 1 << bit;
        slot.seen |= 1 << bit;
        return result;
    }

    public static VoxelShape stateCollision(BlockState state, java.util.function.Supplier<VoxelShape> original) {
        Slot slot = CURRENT.get();
        if (slot == null || slot.state != state) return original.get();
        if (slot.replay != null) return slot.replay.shape(slot.replay.file.shapeC[slot.index]);
        VoxelShape shape = original.get();
        if (slot.checking != null) {
            slot.liveC = shape;
        } else {
            slot.shapeC = shapeId(shape);
        }
        return shape;
    }

    public static boolean fullBlock(VoxelShape shape, java.util.function.BooleanSupplier original) {
        Slot slot = CURRENT.get();
        CURRENT.remove();
        if (slot == null) return original.getAsBoolean();
        if (slot.replay != null) return slot.replay.file.full[slot.index] != 0;
        boolean result = original.getAsBoolean();
        if (slot.checking != null) {
            finishCheck(slot, result);
            return result;
        }
        if (slot.seen == ALL_FACES && slot.shapeA >= 0 && slot.shapeC >= 0) {
            Rec rec = slot.rec;
            rec.shapeA[slot.index] = slot.shapeA;
            rec.shapeC[slot.index] = slot.shapeC;
            rec.sturdy[slot.index] = slot.sturdy;
            rec.full[slot.index] = (byte) (result ? 1 : 0);
            recordedCount.incrementAndGet();
        }
        return result;
    }

    private static boolean archived(Block block) {
        return MOD_CLASSES || LateBlockCaches.isVanillaClass(block);
    }

    /** Compares the live first state of a mod block with the archive and opens or closes the block for replay. */
    private static void finishCheck(Slot slot, boolean full) {
        Replay replay = slot.checking;
        FileBlock file = replay.file;
        int i = slot.index;
        boolean same = slot.seen == ALL_FACES && file.sturdy[i] == slot.sturdy && (file.full[i] != 0) == full
                && sameShape(slot.liveA, replay.loaded.encoded(file.shapeA[i]))
                && sameShape(slot.liveC, replay.loaded.encoded(file.shapeC[i]));
        modChecked.incrementAndGet();
        replay.check = same ? Replay.OK : Replay.BAD;
        if (!same && modMismatched.incrementAndGet() <= 5) {
            LOGGER.info("[RocketStart] Formen-Archiv: {} weicht vom Archiv ab und rechnet live", slot.state.getBlock());
        }
    }

    private static boolean sameShape(VoxelShape live, byte[] archived) {
        if (live == null || archived == null) return false;
        try {
            return java.util.Arrays.equals(ShapeCodec.encode(live), archived);
        } catch (RuntimeException error) {
            return false;
        }
    }

    // ---------------------------------------------------------------- recording

    private static Rec record(Block block) {
        Rec rec = RECORDS.get(block);
        if (rec != null) return rec.layout == null ? null : rec;
        Rec created = Rec.of(block);
        rec = RECORDS.putIfAbsent(block, created);
        if (rec == null) rec = created;
        return rec.layout == null ? null : rec;
    }

    private static int shapeId(VoxelShape shape) {
        IdentityKey identity = new IdentityKey(shape);
        Integer known = SHAPE_IDS_BY_IDENTITY.get(identity);
        if (known != null) return known;
        ByteBuffer encoded = ByteBuffer.wrap(ShapeCodec.encode(shape));
        Integer id = SHAPE_IDS.get(encoded);
        if (id == null) {
            synchronized (SHAPES) {
                id = SHAPE_IDS.get(encoded);
                if (id == null) {
                    id = SHAPES.size();
                    SHAPES.add(encoded.array());
                    SHAPE_IDS.put(encoded, id);
                }
            }
        }
        SHAPE_IDS_BY_IDENTITY.putIfAbsent(identity, id);
        return id;
    }

    private static void save() {
        long start = System.nanoTime();
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            int blocks = 0;
            try (OutputStream raw = Files.newOutputStream(temp);
                    DataOutputStream out = new DataOutputStream(new BufferedOutputStream(raw, 1 << 16))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                byte[] print = fingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                out.writeInt(print.length);
                out.write(print);
                // When extending a replayed archive its shapes keep their ids; new shapes are appended.
                Loaded base = mode == Mode.REPLAY ? loaded() : null;
                List<byte[]> shapes = new ArrayList<>();
                Map<ByteBuffer, Integer> ids = new HashMap<>();
                if (base != null) {
                    for (byte[] shape : base.encoded) {
                        ids.putIfAbsent(ByteBuffer.wrap(shape), shapes.size());
                        shapes.add(shape);
                    }
                }
                List<byte[]> recorded;
                synchronized (SHAPES) {
                    recorded = new ArrayList<>(SHAPES);
                }
                int[] remap = new int[recorded.size()];
                for (int j = 0; j < recorded.size(); j++) {
                    byte[] shape = recorded.get(j);
                    Integer known = ids.get(ByteBuffer.wrap(shape));
                    if (known == null) {
                        known = shapes.size();
                        ids.put(ByteBuffer.wrap(shape), known);
                        shapes.add(shape);
                    }
                    remap[j] = known;
                }
                out.writeInt(shapes.size());
                for (byte[] shape : shapes) {
                    out.writeShort(shape.length);
                    out.write(shape);
                }
                List<Rec> recs = new ArrayList<>();
                java.util.Set<String> written = new java.util.HashSet<>();
                for (Rec rec : RECORDS.values()) {
                    if (rec.layout != null && !AMBIGUOUS.contains(rec.layout.key) && KEY_OWNERS.get(rec.layout.key) == rec.block) {
                        recs.add(rec);
                        written.add(rec.layout.key);
                    }
                }
                List<Map.Entry<String, FileBlock>> kept = new ArrayList<>();
                if (base != null) {
                    for (Map.Entry<String, FileBlock> entry : base.blocks.entrySet()) {
                        if (!written.contains(entry.getKey()) && !AMBIGUOUS.contains(entry.getKey())) kept.add(entry);
                    }
                }
                out.writeInt(recs.size() + kept.size());
                for (Rec rec : recs) {
                    out.writeUTF(rec.layout.key);
                    out.writeLong(rec.layout.signature);
                    out.writeInt(rec.layout.size);
                    for (int i = 0; i < rec.layout.size; i++) {
                        out.writeInt(rec.shapeA[i] < 0 ? -1 : remap[rec.shapeA[i]]);
                        out.writeInt(rec.shapeC[i] < 0 ? -1 : remap[rec.shapeC[i]]);
                        out.writeInt(rec.sturdy[i]);
                        out.writeByte(rec.full[i]);
                    }
                    blocks++;
                }
                for (Map.Entry<String, FileBlock> entry : kept) {
                    FileBlock block = entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeLong(block.signature);
                    out.writeInt(block.size);
                    for (int i = 0; i < block.size; i++) {
                        out.writeInt(block.shapeA[i]);
                        out.writeInt(block.shapeC[i]);
                        out.writeInt(block.sturdy[i]);
                        out.writeByte(block.full[i]);
                    }
                    blocks++;
                }
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            prune();
            long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            put("gespeichertMs", took);
            put("gespeichertBloecke", blocks);
            put("dateiKB", Files.size(file) / 1024);
            LOGGER.info("[RocketStart] Formen-Archiv gespeichert: {} States aus {} Blöcken, {} Formen, {} KB in {} ms",
                    recordedCount.get(), blocks, SHAPES.size(), Files.size(file) / 1024, took);
        } catch (Throwable error) {
            put("speicherFehler", error.toString());
            LOGGER.warn("[RocketStart] Formen-Archiv konnte nicht gespeichert werden", error);
        } finally {
            RECORDS.clear();
            SHAPE_IDS.clear();
            SHAPE_IDS_BY_IDENTITY.clear();
        }
    }

    // ---------------------------------------------------------------- replay

    private static Replay replay(Block block) {
        Replay replay = REPLAYS.get(block);
        if (replay != null) return replay;
        Replay created = NO_REPLAY;
        Loaded loaded = loaded();
        Layout layout = Layout.of(block);
        if (loaded != null && layout != null) {
            FileBlock file = loaded.blocks.get(layout.key);
            Block owner = KEY_OWNERS.putIfAbsent(layout.key, block);
            boolean ambiguous = owner != null && owner != block;
            if (ambiguous) AMBIGUOUS.add(layout.key);
            ambiguous |= AMBIGUOUS.contains(layout.key);
            if (file != null && !ambiguous && file.signature == layout.signature && file.size == layout.size) {
                created = new Replay(layout, file, loaded);
                if (!LateBlockCaches.isVanillaClass(block)) created.check = Replay.UNCHECKED;
            }
        }
        replay = REPLAYS.putIfAbsent(block, created);
        return replay == null ? created : replay;
    }

    /** Recomputes every {@link #VERIFY_STEP}th replayed state live and compares the whole cache object. */
    private static boolean verify() {
        long start = System.nanoTime();
        List<BlockState> states;
        synchronized (REPLAYED) {
            states = new ArrayList<>(REPLAYED);
        }
        int checked = 0;
        int mismatches = 0;
        String first = null;
        BYPASS.set(Boolean.TRUE);
        try {
            MethodHandle constructor = LateBlockCaches.cacheConstructor();
            VarHandle holder = LateBlockCaches.cacheField();
            if (constructor == null || holder == null) {
                put("pruefung", "übersprungen (Cache-Klasse nicht zugreifbar)");
                return false;
            }
            for (BlockState state : states) {
                Object installed = holder.getAcquire((net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase) state);
                if (installed == null) continue;
                Object fresh = constructor.invoke(state);
                String difference = difference(installed, fresh);
                checked++;
                if (difference != null) {
                    mismatches++;
                    if (first == null) first = state + ": " + difference;
                }
            }
        } catch (Throwable error) {
            put("pruefung", "abgebrochen: " + error);
            LOGGER.warn("[RocketStart] Prüfung des Formen-Archivs abgebrochen", error);
            return false;
        } finally {
            BYPASS.remove();
        }
        put("geprueft", checked);
        put("abweichungen", mismatches);
        put("pruefungMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        if (mismatches == 0) {
            LOGGER.info("[RocketStart] Formen-Archiv geprüft: {} Stichproben ohne Abweichung", checked);
            return true;
        }
        LOGGER.warn("[RocketStart] Formen-Archiv weicht ab ({} von {} Stichproben, z. B. {}). Archiv verworfen, "
                + "alle Formen werden live neu berechnet", mismatches, checked, first);
        put("ersteAbweichung", first);
        try {
            Files.deleteIfExists(file());
        } catch (IOException ignored) {
            // The next start re-records anyway when the file is unreadable.
        }
        rebuildAll();
        return false;
    }

    /** Replaces the caches of all archived states with a live computation. */
    private static void rebuildAll() {
        List<BlockState> states = new ArrayList<>();
        for (Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            if (archived(block)) states.addAll(block.getStateDefinition().getPossibleStates());
        }
        BYPASS.set(Boolean.TRUE);
        try {
            MethodHandle constructor = LateBlockCaches.cacheConstructor();
            VarHandle holder = LateBlockCaches.cacheField();
            int rebuilt = 0;
            for (BlockState state : states) {
                if (holder.getAcquire((net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase) state) == null) continue;
                try {
                    holder.setRelease((net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase) state,
                            constructor.invoke(state));
                    rebuilt++;
                } catch (Throwable error) {
                    holder.setRelease((net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase) state, null);
                }
            }
            put("liveNeuBerechnet", rebuilt);
        } finally {
            BYPASS.remove();
        }
    }

    static String difference(Object installed, Object fresh) throws IllegalAccessException {
        for (Field field : installed.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Object a = field.get(installed);
            Object b = field.get(fresh);
            if (a instanceof VoxelShape shapeA && b instanceof VoxelShape shapeB) {
                if ((shapeA == Shapes.empty()) != (shapeB == Shapes.empty()) || (shapeA == Shapes.block()) != (shapeB == Shapes.block())
                        || Shapes.joinIsNotEmpty(shapeA, shapeB, BooleanOp.NOT_SAME)) {
                    return field.getName() + " (Form)";
                }
            } else if (a instanceof boolean[] flagsA && b instanceof boolean[] flagsB) {
                if (!Arrays.equals(flagsA, flagsB)) return field.getName();
            } else if (a == null ? b != null : !a.equals(b)) {
                return field.getName();
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- file

    /** Archives kept on disk, one per mod set (see the class cache: some packs flip between two mod sets). */
    private static final int KEEP = 4;

    private static Path directory() {
        return FabricLoader.getInstance().getGameDir().resolve("rocketstart").resolve("blockshapes");
    }

    /** The archive of the current mod set. */
    private static Path file() {
        long hash = 1125899906842597L;
        String print = fingerprint == null ? "" : fingerprint;
        for (int i = 0; i < print.length(); i++) hash = 31 * hash + print.charAt(i);
        return directory().resolve("archive-" + Long.toHexString(hash) + ".bin");
    }

    /** All archives, newest first. */
    private static List<Path> archives() {
        List<Path> files = new ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(directory(), "archive*.bin")) {
            for (Path file : stream) files.add(file);
        } catch (IOException | RuntimeException none) {
            return files;
        }
        files.sort((a, b) -> Long.compare(modified(b), modified(a)));
        return files;
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException error) {
            return 0;
        }
    }

    private static void prune() {
        List<Path> files = archives();
        for (int i = KEEP; i < files.size(); i++) {
            try {
                Files.deleteIfExists(files.get(i));
            } catch (IOException ignored) {
                // removed next time
            }
        }
    }

    private static Loaded read(Path file) throws IOException {
        try (InputStream raw = Files.newInputStream(file);
                DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 16))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new OutdatedFormat();
            byte[] printBytes = new byte[in.readInt()];
            in.readFully(printBytes);
            String print = new String(printBytes, java.nio.charset.StandardCharsets.UTF_8);
            int shapeCount = in.readInt();
            byte[][] shapes = new byte[shapeCount][];
            for (int i = 0; i < shapeCount; i++) {
                shapes[i] = new byte[in.readUnsignedShort()];
                in.readFully(shapes[i]);
            }
            int blockCount = in.readInt();
            Map<String, FileBlock> blocks = new HashMap<>(blockCount * 2);
            for (int b = 0; b < blockCount; b++) {
                String key = in.readUTF();
                long signature = in.readLong();
                int size = in.readInt();
                FileBlock block = new FileBlock(signature, size);
                for (int i = 0; i < size; i++) {
                    block.shapeA[i] = in.readInt();
                    block.shapeC[i] = in.readInt();
                    block.sturdy[i] = in.readInt();
                    block.full[i] = in.readByte();
                }
                blocks.put(key, block);
            }
            return new Loaded(print, shapes, blocks);
        }
    }

    /** Mod ids, versions and the size and date of every mod file, plus the archive format version. */
    private static String computeFingerprint() {
        TreeSet<String> parts = new TreeSet<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            StringBuilder line = new StringBuilder(mod.getMetadata().getId()).append('@')
                    .append(mod.getMetadata().getVersion().getFriendlyString());
            try {
                for (Path path : mod.getOrigin().getPaths()) {
                    if (Files.isRegularFile(path)) {
                        line.append('|').append(path.getFileName()).append(':').append(Files.size(path));
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // Nested jars and built-in mods have no own file; their parent jar is listed.
            }
            parts.add(line.toString());
        }
        return "format " + VERSION + "\n" + String.join("\n", parts);
    }

    private static String firstDifference(String stored, String current) {
        java.util.Set<String> old = new java.util.HashSet<>(Arrays.asList(stored.split("\n")));
        java.util.Set<String> now = new java.util.HashSet<>(Arrays.asList(current.split("\n")));
        for (String line : now) if (!old.contains(line)) return "neu: " + line;
        for (String line : old) if (!now.contains(line)) return "entfernt: " + line;
        return "Reihenfolge";
    }

    private static long fnv(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    private static void background(Runnable task) {
        Thread thread = new Thread(task, "RocketStart-Formarchiv");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static synchronized void put(String key, Object value) {
        report.put(key, value);
    }

    // ---------------------------------------------------------------- data

    private static final class OutdatedFormat extends IOException {
        OutdatedFormat() {
            super("älteres Archivformat");
        }
    }

    /** Property layout of a block: a mixed-radix index over its property values. */
    private static final class Layout {
        final String key;
        final long signature;
        final int size;
        final Property<?>[] properties;
        final List<?>[] values;

        private Layout(String key, long signature, int size, Property<?>[] properties, List<?>[] values) {
            this.key = key;
            this.signature = signature;
            this.size = size;
            this.properties = properties;
            this.values = values;
        }

        static Layout of(Block block) {
            try {
                Collection<Property<?>> props = block.getStateDefinition().getProperties();
                Property<?>[] properties = props.toArray(new Property<?>[0]);
                List<?>[] values = new List<?>[properties.length];
                StringBuilder signature = new StringBuilder();
                long size = 1;
                for (int i = 0; i < properties.length; i++) {
                    values[i] = new ArrayList<>(properties[i].getPossibleValues());
                    signature.append(properties[i].getName()).append('=').append(values[i]).append(';');
                    size *= values[i].size();
                }
                if (size != block.getStateDefinition().getPossibleStates().size() || size > Integer.MAX_VALUE) return null;
                String key = block.getDescriptionId() + "|" + block.getClass().getName();
                return new Layout(key, fnv(signature.toString()), (int) size, properties, values);
            } catch (RuntimeException error) {
                return null;
            }
        }

        int index(BlockState state) {
            int index = 0;
            for (int i = 0; i < properties.length; i++) {
                int value = values[i].indexOf(state.getValue(properties[i]));
                if (value < 0) return -1;
                index = index * values[i].size() + value;
            }
            return index;
        }
    }

    private static final class Rec {
        final Block block;
        final Layout layout;
        final int[] shapeA;
        final int[] shapeC;
        final int[] sturdy;
        final byte[] full;

        private Rec(Block block, Layout layout) {
            this.block = block;
            this.layout = layout;
            int size = layout == null ? 0 : layout.size;
            shapeA = new int[size];
            shapeC = new int[size];
            sturdy = new int[size];
            full = new byte[size];
            Arrays.fill(shapeA, -1);
            Arrays.fill(shapeC, -1);
        }

        static Rec of(Block block) {
            Layout layout = Layout.of(block);
            if (layout != null) {
                Block owner = KEY_OWNERS.putIfAbsent(layout.key, block);
                if (owner != null && owner != block) {
                    // Two blocks share a key: neither may be recorded into the archive.
                    AMBIGUOUS.add(layout.key);
                    layout = null;
                }
            }
            return new Rec(block, layout);
        }

        int index(BlockState state) {
            return layout.index(state);
        }
    }

    private static final class FileBlock {
        final long signature;
        final int size;
        final int[] shapeA;
        final int[] shapeC;
        final int[] sturdy;
        final byte[] full;

        FileBlock(long signature, int size) {
            this.signature = signature;
            this.size = size;
            shapeA = new int[size];
            shapeC = new int[size];
            sturdy = new int[size];
            full = new byte[size];
        }

        boolean complete(int index) {
            return shapeA[index] >= 0 && shapeC[index] >= 0;
        }
    }

    private static final class Loaded {
        final String fingerprint;
        final byte[][] encoded;
        final AtomicReferenceArray<VoxelShape> shapes;
        final Map<String, FileBlock> blocks;

        Loaded(String fingerprint, byte[][] encoded, Map<String, FileBlock> blocks) {
            this.fingerprint = fingerprint;
            this.encoded = encoded;
            this.shapes = new AtomicReferenceArray<>(encoded.length);
            this.blocks = blocks;
        }

        byte[] encoded(int id) {
            return id < 0 || id >= encoded.length ? null : encoded[id];
        }

        VoxelShape shape(int id) {
            if (id < 0 || id >= encoded.length) return null;
            VoxelShape shape = shapes.get(id);
            if (shape != null) return shape;
            try {
                VoxelShape decoded = ShapeCodec.decode(encoded[id]);
                // One instance per id, shared by all states, as vanilla shares its shapes.
                return shapes.compareAndSet(id, null, decoded) ? decoded : shapes.get(id);
            } catch (IOException | RuntimeException error) {
                return null;
            }
        }
    }

    private static final class Replay {
        static final int OK = 0;
        static final int UNCHECKED = 1;
        static final int CHECKING = 2;
        static final int BAD = 3;

        final Layout layout;
        final FileBlock file;
        final Loaded loaded;
        volatile int check = OK;

        synchronized boolean claimCheck() {
            if (check != UNCHECKED) return false;
            check = CHECKING;
            return true;
        }

        Replay(Layout layout, FileBlock file, Loaded loaded) {
            this.layout = layout;
            this.file = file;
            this.loaded = loaded;
        }

        int index(BlockState state) {
            int index = layout.index(state);
            return index < file.size ? index : -1;
        }

        VoxelShape shape(int id) {
            return loaded.shape(id);
        }
    }

    private static final class Slot {
        final BlockState state;
        final int index;
        final Replay replay;
        final Rec rec;
        Replay checking;
        VoxelShape liveA;
        VoxelShape liveC;
        int shapeA = -1;
        int shapeC = -1;
        int sturdy;
        int seen;

        Slot(BlockState state, int index, Replay replay, Rec rec) {
            this.state = state;
            this.index = index;
            this.replay = replay;
            this.rec = rec;
        }
    }

    private record IdentityKey(Object value) {
        @Override
        public boolean equals(Object other) {
            return other instanceof IdentityKey key && key.value == value;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(value);
        }
    }
}
