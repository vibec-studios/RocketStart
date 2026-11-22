package dev.henny.rocketstart.blockstate;

import dev.henny.rocketstart.mixin.blockstate.ArrayVoxelShapeInvoker;
import dev.henny.rocketstart.mixin.blockstate.VoxelShapeAccessor;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Exact binary form of a {@link VoxelShape}: the voxel grid plus the coordinates of its cell borders. Decoding gives a
 * shape with the same geometry and the same grid. The two vanilla singletons keep their identity, because vanilla
 * compares against them with {@code ==}. Single boxes of non-vanilla shape classes (Lithium's specialised cuboids)
 * are rebuilt through {@link Shapes#create(AABB)} so that such mods can specialise them again.
 */
final class ShapeCodec {
    static final byte EMPTY = 0;
    static final byte BLOCK = 1;
    static final byte CUBE = 2;
    static final byte ARRAY = 3;
    static final byte BOX = 4;

    private ShapeCodec() {}

    static byte[] encode(VoxelShape shape) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(bytes);
            if (shape == Shapes.empty()) {
                out.writeByte(EMPTY);
            } else if (shape == Shapes.block()) {
                out.writeByte(BLOCK);
            } else if (shape.getClass() == CubeVoxelShape.class) {
                out.writeByte(CUBE);
                writeDiscrete(out, ((VoxelShapeAccessor) shape).rocketstart$discrete());
            } else if (!shape.getClass().getName().startsWith("net.minecraft.") && singleBox(shape) != null) {
                AABB box = singleBox(shape);
                out.writeByte(BOX);
                out.writeDouble(box.minX);
                out.writeDouble(box.minY);
                out.writeDouble(box.minZ);
                out.writeDouble(box.maxX);
                out.writeDouble(box.maxY);
                out.writeDouble(box.maxZ);
            } else {
                out.writeByte(ARRAY);
                for (Direction.Axis axis : Direction.Axis.values()) {
                    DoubleList coords = shape.getCoords(axis);
                    out.writeShort(coords.size());
                    for (int i = 0; i < coords.size(); i++) out.writeDouble(coords.getDouble(i));
                }
                writeDiscrete(out, ((VoxelShapeAccessor) shape).rocketstart$discrete());
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static VoxelShape decode(byte[] data) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(data));
        byte tag = in.readByte();
        switch (tag) {
            case EMPTY:
                return Shapes.empty();
            case BLOCK:
                return Shapes.block();
            case CUBE:
                return dev.henny.rocketstart.mixin.blockstate.CubeVoxelShapeInvoker.rocketstart$create(readDiscrete(in));
            case BOX:
                return Shapes.create(new AABB(in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readDouble()));
            case ARRAY: {
                DoubleList[] coords = new DoubleList[3];
                for (int axis = 0; axis < 3; axis++) {
                    double[] values = new double[in.readUnsignedShort()];
                    for (int i = 0; i < values.length; i++) values[i] = in.readDouble();
                    coords[axis] = DoubleArrayList.wrap(values);
                }
                return ArrayVoxelShapeInvoker.rocketstart$create(readDiscrete(in), coords[0], coords[1], coords[2]);
            }
            default:
                throw new IOException("unbekannter Formtyp " + tag);
        }
    }

    private static AABB singleBox(VoxelShape shape) {
        List<AABB> boxes = shape.toAabbs();
        return boxes.size() == 1 ? boxes.get(0) : null;
    }

    private static void writeDiscrete(DataOutputStream out, DiscreteVoxelShape discrete) throws IOException {
        int x = discrete.getXSize();
        int y = discrete.getYSize();
        int z = discrete.getZSize();
        out.writeShort(x);
        out.writeShort(y);
        out.writeShort(z);
        long word = 0;
        int bit = 0;
        for (int i = 0; i < x; i++) {
            for (int j = 0; j < y; j++) {
                for (int k = 0; k < z; k++) {
                    if (discrete.isFull(i, j, k)) word |= 1L << bit;
                    if (++bit == 64) {
                        out.writeLong(word);
                        word = 0;
                        bit = 0;
                    }
                }
            }
        }
        if (bit > 0) out.writeLong(word);
    }

    private static DiscreteVoxelShape readDiscrete(DataInputStream in) throws IOException {
        int x = in.readUnsignedShort();
        int y = in.readUnsignedShort();
        int z = in.readUnsignedShort();
        BitSetDiscreteVoxelShape discrete = new BitSetDiscreteVoxelShape(x, y, z);
        long word = 0;
        int bit = 64;
        for (int i = 0; i < x; i++) {
            for (int j = 0; j < y; j++) {
                for (int k = 0; k < z; k++) {
                    if (bit == 64) {
                        word = in.readLong();
                        bit = 0;
                    }
                    if ((word & (1L << bit++)) != 0) discrete.fill(i, j, k);
                }
            }
        }
        return discrete;
    }
}
