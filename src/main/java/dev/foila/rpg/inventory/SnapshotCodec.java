package dev.foila.rpg.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * {@link GroupSnapshot} 的二進位格式（資料庫的 data 欄位與玩家資料中的待寫入副本都用它）。
 *
 * <pre>
 * int    MAGIC ("FWIV")
 * short  格式版本
 * long   revision
 * UTF    group
 * int    區段數
 * 每個區段：UTF 項目名稱、int 長度、內容
 * </pre>
 * 每個項目是一個有長度的區段，讀到不認得的項目名稱會略過，讓日後新增項目時舊資料仍可讀。
 */
public final class SnapshotCodec {

    static final int MAGIC = 0x46574956;
    static final short FORMAT = 1;
    /** 單格物品或區段的上限，避免損壞的資料造成超大配置。 */
    private static final int MAX_BLOB = 16 * 1024 * 1024;
    private static final int MAX_SLOTS = 1024;

    private SnapshotCodec() {
    }

    public static byte[] encode(GroupSnapshot s) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeShort(FORMAT);
            out.writeLong(s.revision());
            out.writeUTF(s.group());
            out.writeInt(s.aspects().size());
            for (InventoryAspect a : InventoryAspect.values()) {
                if (!s.has(a)) {
                    continue;
                }
                ByteArrayOutputStream sec = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(sec);
                switch (a) {
                    case INVENTORY -> writeItems(o, s.inventory());
                    case ENDER_CHEST -> writeItems(o, s.enderChest());
                    case EXPERIENCE -> {
                        GroupSnapshot.Experience e = s.experience();
                        o.writeInt(e.level());
                        o.writeFloat(e.progress());
                        o.writeInt(e.total());
                    }
                    case HEALTH -> o.writeDouble(s.health());
                    case FOOD -> {
                        GroupSnapshot.Food f = s.food();
                        o.writeInt(f.level());
                        o.writeFloat(f.saturation());
                        o.writeFloat(f.exhaustion());
                    }
                    case POTION_EFFECTS -> {
                        o.writeInt(s.effects().size());
                        for (GroupSnapshot.Effect e : s.effects()) {
                            o.writeUTF(e.type());
                            o.writeInt(e.duration());
                            o.writeInt(e.amplifier());
                            o.writeBoolean(e.ambient());
                            o.writeBoolean(e.particles());
                            o.writeBoolean(e.icon());
                        }
                    }
                }
                o.flush();
                out.writeUTF(a.key());
                out.writeInt(sec.size());
                sec.writeTo(out);
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static GroupSnapshot decode(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            readHeader(in);
            long revision = in.readLong();
            String group = in.readUTF();
            int sections = in.readInt();
            if (sections < 0 || sections > 64) {
                throw new IllegalArgumentException("區段數不合理：" + sections);
            }
            Set<InventoryAspect> aspects = EnumSet.noneOf(InventoryAspect.class);
            List<byte[]> inventory = null;
            List<byte[]> ender = null;
            GroupSnapshot.Experience exp = null;
            Double health = null;
            GroupSnapshot.Food food = null;
            List<GroupSnapshot.Effect> effects = null;
            for (int i = 0; i < sections; i++) {
                String name = in.readUTF();
                byte[] body = readBlob(in);
                Optional<InventoryAspect> aspect = InventoryAspect.fromKey(name);
                if (aspect.isEmpty()) {
                    continue; // 較新版本的項目：略過
                }
                DataInputStream s = new DataInputStream(new ByteArrayInputStream(body));
                switch (aspect.get()) {
                    case INVENTORY -> inventory = readItems(s);
                    case ENDER_CHEST -> ender = readItems(s);
                    case EXPERIENCE -> exp = new GroupSnapshot.Experience(s.readInt(), s.readFloat(), s.readInt());
                    case HEALTH -> health = s.readDouble();
                    case FOOD -> food = new GroupSnapshot.Food(s.readInt(), s.readFloat(), s.readFloat());
                    case POTION_EFFECTS -> {
                        int n = s.readInt();
                        if (n < 0 || n > MAX_SLOTS) {
                            throw new IllegalArgumentException("藥水效果數量不合理：" + n);
                        }
                        effects = new ArrayList<>(n);
                        for (int k = 0; k < n; k++) {
                            effects.add(new GroupSnapshot.Effect(s.readUTF(), s.readInt(), s.readInt(),
                                    s.readBoolean(), s.readBoolean(), s.readBoolean()));
                        }
                    }
                }
                aspects.add(aspect.get());
            }
            return new GroupSnapshot(group, revision, aspects, inventory, ender, exp, health, food, effects);
        } catch (IOException ex) {
            throw new IllegalArgumentException("背包快照格式錯誤（資料不完整）", ex);
        }
    }

    /** 只讀出 revision（不解整份）。 */
    public static long peekRevision(byte[] data) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            readHeader(in);
            return in.readLong();
        } catch (IOException ex) {
            throw new IllegalArgumentException("背包快照格式錯誤（資料不完整）", ex);
        }
    }

    private static void readHeader(DataInputStream in) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException("不是背包快照資料");
        }
        short format = in.readShort();
        if (format != FORMAT) {
            throw new IllegalArgumentException("不支援的背包快照格式版本 " + format + "（插件版本太舊？）");
        }
    }

    private static void writeItems(DataOutputStream o, List<byte[]> items) throws IOException {
        o.writeInt(items.size());
        for (byte[] b : items) {
            o.writeInt(b == null ? 0 : b.length);
            if (b != null) {
                o.write(b);
            }
        }
    }

    private static List<byte[]> readItems(DataInputStream s) throws IOException {
        int n = s.readInt();
        if (n < 0 || n > MAX_SLOTS) {
            throw new IllegalArgumentException("格子數量不合理：" + n);
        }
        List<byte[]> items = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            items.add(readBlob(s));
        }
        return items;
    }

    private static byte[] readBlob(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > MAX_BLOB) {
            throw new IllegalArgumentException("長度不合理：" + len);
        }
        byte[] b = new byte[len];
        in.readFully(b);
        return b;
    }
}
