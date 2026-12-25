package dev.foila.rpg.skill.mode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 技能模式存起來的背包（純資料，不依賴 Bukkit）。物品是 Paper 的 {@code ItemStack#serializeAsBytes} 位元組，
 * 空格是長度 0 的陣列。
 *
 * @param heldSlot 進入時選中的快捷欄格（0～8），離開時還原
 * @param storage  主背包 36 格（快捷欄 0～8 與背包 9～35），照原本位置還原
 * @param extras   進入後才拿到的東西（被別的插件直接塞進背包、游標上的物品）；離開時放回背包，放不下的掉在腳邊
 */
public record StashCodec(int heldSlot, List<byte[]> storage, List<byte[]> extras) {

    private static final int MAGIC = 0x46534D31; // "FSM1"
    private static final int MAX_ITEMS = 4096;
    private static final int MAX_ITEM_BYTES = 8 * 1024 * 1024;

    public StashCodec {
        if (heldSlot < 0 || heldSlot > 8) {
            heldSlot = 0;
        }
        storage = List.copyOf(storage.stream().map(b -> b == null ? new byte[0] : b).toList());
        extras = List.copyOf(extras.stream().filter(b -> b != null && b.length > 0).toList());
    }

    /** 加上一件之後才拿到的物品。 */
    public StashCodec withExtra(byte[] item) {
        List<byte[]> e = new ArrayList<>(extras);
        e.add(item);
        return new StashCodec(heldSlot, storage, e);
    }

    /** 有幾件非空的物品（存檔與稽核用）。 */
    public int itemCount() {
        int n = extras.size();
        for (byte[] b : storage) {
            if (b.length > 0) {
                n++;
            }
        }
        return n;
    }

    public byte[] encode() {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeInt(MAGIC);
            out.writeByte(heldSlot);
            writeList(out, storage);
            writeList(out, extras);
            out.flush();
            return bos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void writeList(DataOutputStream out, List<byte[]> items) throws IOException {
        out.writeInt(items.size());
        for (byte[] b : items) {
            out.writeInt(b.length);
            out.write(b);
        }
    }

    public static StashCodec decode(byte[] data) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC) {
                throw new IllegalArgumentException("不是技能模式背包檔");
            }
            int held = in.readByte();
            List<byte[]> storage = readList(in);
            List<byte[]> extras = readList(in);
            if (in.read() != -1) {
                throw new IllegalArgumentException("檔案結尾有多餘資料");
            }
            return new StashCodec(held, storage, extras);
        } catch (IOException ex) {
            throw new IllegalArgumentException("技能模式背包檔已損壞：" + ex.getMessage(), ex);
        }
    }

    private static List<byte[]> readList(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_ITEMS) {
            throw new IOException("物品數不合理：" + n);
        }
        List<byte[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int len = in.readInt();
            if (len < 0 || len > MAX_ITEM_BYTES) {
                throw new IOException("物品長度不合理：" + len);
            }
            byte[] b = new byte[len];
            in.readFully(b);
            out.add(b);
        }
        return out;
    }
}
