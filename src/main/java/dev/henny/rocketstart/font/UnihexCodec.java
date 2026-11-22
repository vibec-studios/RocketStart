package dev.henny.rocketstart.font;

import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import net.minecraft.client.gui.font.CodepointMap;
import net.minecraft.client.gui.font.providers.UnihexProvider;

/**
 * Serializes the parsed glyph table of a {@link UnihexProvider}. The nested glyph and line records are not
 * accessible, so they are located by their record shape instead of by name (works with intermediary names too).
 * Access goes through LambdaMetafactory-generated factories: plain reflection is several times slower than parsing
 * while the JIT is still cold, which is exactly the situation during startup.
 */
final class UnihexCodec {
    static final int MAGIC = 0x52535546; // "RSUF"
    static final int VERSION = 1;
    private static final int MAX_CODEPOINT = 0x10FFFF;
    private static final int MAX_ROWS = 64;
    private static final int GLYPH_HEADER = 11;
    private static final byte BYTES = 1;
    private static final byte SHORTS = 2;
    private static final byte INTS = 3;

    public interface ProviderFactory { Object make(CodepointMap<?> glyphs); }
    public interface GlyphFactory { Object make(UnihexProvider.LineData contents, int left, int right); }
    public interface ByteFactory { Object make(byte[] rows); }
    public interface ShortFactory { Object make(short[] rows); }
    public interface IntFactory { Object make(int[] rows, int bitWidth); }

    private final ProviderFactory provider;
    private final Field glyphs;
    private final Class<?> glyphClass;
    private final GlyphFactory glyph;
    private final Function<Object, Object> glyphContents;
    private final ToIntFunction<Object> glyphLeft;
    private final ToIntFunction<Object> glyphRight;
    private final Class<?> byteClass;
    private final ByteFactory byteContents;
    private final Function<Object, Object> byteArray;
    private final Class<?> shortClass;
    private final ShortFactory shortContents;
    private final Function<Object, Object> shortArray;
    private final Class<?> intClass;
    private final IntFactory intContents;
    private final Function<Object, Object> intArray;

    private UnihexCodec() throws Throwable {
        Field found = null;
        for (Field field : UnihexProvider.class.getDeclaredFields()) {
            if (field.getType() == CodepointMap.class && !Modifier.isStatic(field.getModifiers())) {
                if (found != null) throw new NoSuchFieldException("Ambiguous glyph map");
                found = field;
            }
        }
        if (found == null) throw new NoSuchFieldException("Glyph map");
        found.setAccessible(true);
        glyphs = found;

        Class<?> glyphType = null, bytesType = null, shortsType = null, intsType = null;
        for (Class<?> nested : UnihexProvider.class.getDeclaredClasses()) {
            if (!nested.isRecord()) continue;
            Class<?>[] types = Arrays.stream(nested.getRecordComponents()).map(RecordComponent::getType).toArray(Class<?>[]::new);
            if (Arrays.equals(types, new Class<?>[]{UnihexProvider.LineData.class, int.class, int.class})) glyphType = nested;
            if (!UnihexProvider.LineData.class.isAssignableFrom(nested)) continue;
            if (Arrays.equals(types, new Class<?>[]{byte[].class})) bytesType = nested;
            else if (Arrays.equals(types, new Class<?>[]{short[].class})) shortsType = nested;
            else if (Arrays.equals(types, new Class<?>[]{int[].class, int.class})) intsType = nested;
        }
        if (glyphType == null || bytesType == null || shortsType == null || intsType == null) {
            throw new ClassNotFoundException("Unexpected UnihexProvider structure");
        }
        glyphClass = glyphType;
        byteClass = bytesType;
        shortClass = shortsType;
        intClass = intsType;

        provider = factory(UnihexProvider.class, ProviderFactory.class, CodepointMap.class);
        glyph = factory(glyphType, GlyphFactory.class, UnihexProvider.LineData.class, int.class, int.class);
        byteContents = factory(bytesType, ByteFactory.class, byte[].class);
        shortContents = factory(shortsType, ShortFactory.class, short[].class);
        intContents = factory(intsType, IntFactory.class, int[].class, int.class);
        RecordComponent[] parts = glyphType.getRecordComponents();
        glyphContents = getter(glyphType, parts[0]);
        glyphLeft = intGetter(glyphType, parts[1]);
        glyphRight = intGetter(glyphType, parts[2]);
        byteArray = getter(bytesType, bytesType.getRecordComponents()[0]);
        shortArray = getter(shortsType, shortsType.getRecordComponents()[0]);
        intArray = getter(intsType, intsType.getRecordComponents()[0]);
    }

    private static <T> T factory(Class<?> target, Class<T> type, Class<?>... parameters) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
        MethodHandle constructor = lookup.findConstructor(target, MethodType.methodType(void.class, parameters));
        MethodType erased = MethodType.methodType(Object.class, parameters);
        var site = LambdaMetafactory.metafactory(lookup, "make", MethodType.methodType(type), erased, constructor,
                MethodType.methodType(target, parameters));
        return type.cast(site.getTarget().invoke());
    }

    @SuppressWarnings("unchecked")
    private static Function<Object, Object> getter(Class<?> target, RecordComponent component) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
        MethodHandle accessor = lookup.unreflect(component.getAccessor());
        var site = LambdaMetafactory.metafactory(lookup, "apply", MethodType.methodType(Function.class),
                MethodType.methodType(Object.class, Object.class), accessor, MethodType.methodType(component.getType(), target));
        return (Function<Object, Object>) site.getTarget().invoke();
    }

    @SuppressWarnings("unchecked")
    private static ToIntFunction<Object> intGetter(Class<?> target, RecordComponent component) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
        MethodHandle accessor = lookup.unreflect(component.getAccessor());
        var site = LambdaMetafactory.metafactory(lookup, "applyAsInt", MethodType.methodType(ToIntFunction.class),
                MethodType.methodType(int.class, Object.class), accessor, MethodType.methodType(int.class, target));
        return (ToIntFunction<Object>) site.getTarget().invoke();
    }

    private static final class Holder {
        static final UnihexCodec INSTANCE;
        static final Throwable FAILURE;

        static {
            UnihexCodec codec = null;
            Throwable failure = null;
            try {
                codec = new UnihexCodec();
            } catch (Throwable error) {
                failure = error;
            }
            INSTANCE = codec;
            FAILURE = failure;
        }
    }

    static UnihexCodec get() throws ReflectiveOperationException {
        if (Holder.INSTANCE == null) throw new ReflectiveOperationException("Unihex codec unavailable", Holder.FAILURE);
        return Holder.INSTANCE;
    }

    private static final class Writer {
        ByteBuffer out = ByteBuffer.allocate(1 << 20);

        void ensure(int bytes) {
            if (out.remaining() >= bytes) return;
            ByteBuffer grown = ByteBuffer.allocate(Math.max(out.capacity() * 2, out.position() + bytes));
            out.flip();
            grown.put(out);
            out = grown;
        }
    }

    byte[] encode(UnihexProvider source) throws ReflectiveOperationException {
        CodepointMap<?> map = (CodepointMap<?>) glyphs.get(source);
        Writer writer = new Writer();
        writer.out.putInt(MAGIC).putInt(VERSION).putInt(0);
        int[] count = new int[1];
        map.forEach((codepoint, value) -> {
            writeGlyph(writer, codepoint, value);
            count[0]++;
        });
        writer.out.putInt(8, count[0]);
        return Arrays.copyOf(writer.out.array(), writer.out.position());
    }

    private void writeGlyph(Writer writer, int codepoint, Object value) {
        if (value == null || value.getClass() != glyphClass) throw new IllegalStateException("Unexpected glyph type");
        Object contents = glyphContents.apply(value);
        int left = glyphLeft.applyAsInt(value);
        int right = glyphRight.applyAsInt(value);
        if (left != (short) left || right != (short) right) throw new IllegalStateException("Glyph bounds out of range");
        Class<?> type = contents == null ? null : contents.getClass();
        if (type == byteClass) {
            byte[] rows = (byte[]) byteArray.apply(contents);
            header(writer, codepoint, BYTES, 0, left, right, rows.length, rows.length);
            writer.out.put(rows);
        } else if (type == shortClass) {
            short[] rows = (short[]) shortArray.apply(contents);
            header(writer, codepoint, SHORTS, 0, left, right, rows.length, rows.length * 2);
            for (short row : rows) writer.out.putShort(row);
        } else if (type == intClass) {
            int[] rows = (int[]) intArray.apply(contents);
            int bitWidth = ((UnihexProvider.LineData) contents).bitWidth();
            header(writer, codepoint, INTS, bitWidth, left, right, rows.length, rows.length * 4);
            for (int row : rows) writer.out.putInt(row);
        } else {
            throw new IllegalStateException("Unexpected line data type");
        }
    }

    private static void header(Writer writer, int codepoint, byte kind, int bitWidth, int left, int right, int rows, int payload) {
        if (rows > MAX_ROWS || bitWidth < 0 || bitWidth > 255) throw new IllegalStateException("Unexpected glyph shape");
        writer.ensure(GLYPH_HEADER + payload);
        writer.out.putInt(codepoint).put(kind).put((byte) bitWidth).putShort((short) left).putShort((short) right).put((byte) rows);
    }

    UnihexProvider decode(ByteBuffer blob) {
        ByteBuffer in = blob.duplicate();
        if (in.remaining() < 12 || in.getInt() != MAGIC || in.getInt() != VERSION) throw new IllegalArgumentException("Unknown font cache format");
        int count = in.getInt();
        if (count < 0 || count > MAX_CODEPOINT + 1 || count > in.remaining() / GLYPH_HEADER) throw new IllegalArgumentException("Invalid glyph count");
        Class<?> arrayClass = glyphClass.arrayType();
        CodepointMap<Object> map = new CodepointMap<>(size -> (Object[]) Array.newInstance(glyphClass, size),
                size -> (Object[][]) Array.newInstance(arrayClass, size));
        for (int i = 0; i < count; i++) {
            if (in.remaining() < GLYPH_HEADER) throw new IllegalArgumentException("Truncated glyph");
            int codepoint = in.getInt();
            byte kind = in.get();
            int bitWidth = in.get() & 0xFF;
            short left = in.getShort();
            short right = in.getShort();
            int rows = in.get() & 0xFF;
            if (codepoint < 0 || codepoint > MAX_CODEPOINT || rows > MAX_ROWS) throw new IllegalArgumentException("Invalid glyph");
            Object contents;
            switch (kind) {
                case BYTES -> {
                    byte[] data = new byte[rows];
                    in.get(data);
                    contents = byteContents.make(data);
                }
                case SHORTS -> {
                    short[] data = new short[rows];
                    for (int row = 0; row < rows; row++) data[row] = in.getShort();
                    contents = shortContents.make(data);
                }
                case INTS -> {
                    int[] data = new int[rows];
                    for (int row = 0; row < rows; row++) data[row] = in.getInt();
                    contents = intContents.make(data, bitWidth);
                }
                default -> throw new IllegalArgumentException("Invalid glyph kind");
            }
            if (map.put(codepoint, glyph.make((UnihexProvider.LineData) contents, left, right)) != null) {
                throw new IllegalArgumentException("Duplicate codepoint");
            }
        }
        if (in.hasRemaining()) throw new IllegalArgumentException("Trailing font cache data");
        return (UnihexProvider) provider.make(map);
    }
}
