package dev.foila.rpg.skill.mode;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 技能模式背包檔：編碼、原子寫入、讀回、留底。 */
class StashFilesTest {

    private static List<byte[]> storage() {
        List<byte[]> s = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            s.add(i % 5 == 0 ? new byte[]{(byte) i, 1, 2, 3} : new byte[0]);
        }
        return s;
    }

    @Test
    void codecRoundTripKeepsSlotsAndExtras() {
        StashCodec c = new StashCodec(3, storage(), List.of(new byte[]{9, 9})).withExtra(new byte[]{7});
        StashCodec back = StashCodec.decode(c.encode());
        Assertions.assertEquals(3, back.heldSlot());
        Assertions.assertEquals(36, back.storage().size());
        for (int i = 0; i < 36; i++) {
            Assertions.assertArrayEquals(c.storage().get(i), back.storage().get(i), "第 " + i + " 格");
        }
        Assertions.assertEquals(2, back.extras().size());
        Assertions.assertArrayEquals(new byte[]{7}, back.extras().get(1));
        Assertions.assertEquals(8 + 2, back.itemCount());
    }

    @Test
    void corruptDataIsRejected() {
        byte[] data = new StashCodec(0, storage(), List.of()).encode();
        byte[] cut = java.util.Arrays.copyOf(data, data.length - 3);
        Assertions.assertThrows(IllegalArgumentException.class, () -> StashCodec.decode(cut));
        Assertions.assertThrows(IllegalArgumentException.class, () -> StashCodec.decode(new byte[]{1, 2, 3, 4, 5}));
        Assertions.assertEquals(0, new StashCodec(42, List.of(), List.of()).heldSlot(), "選中格超出範圍改成 0");
    }

    @Test
    void writeReadDeleteAndArchive(@TempDir Path dir) throws Exception {
        StashFiles files = new StashFiles(dir.resolve("skillmode"));
        UUID a = UUID.randomUUID();
        Assertions.assertFalse(files.exists(a));
        Assertions.assertTrue(files.read(a).isEmpty());
        files.write(a, new StashCodec(5, storage(), List.of()));
        Assertions.assertTrue(files.exists(a));
        Assertions.assertFalse(Files.exists(files.dir().resolve(a + ".dat.tmp")), "暫存檔已改名");
        Assertions.assertEquals(5, files.read(a).orElseThrow().heldSlot());
        files.write(a, new StashCodec(6, storage(), List.of(new byte[]{1})));
        Assertions.assertEquals(6, files.read(a).orElseThrow().heldSlot(), "覆寫");
        Path old = files.archive(a, "stale").orElseThrow();
        Assertions.assertFalse(files.exists(a));
        Assertions.assertTrue(Files.exists(old));
        Assertions.assertTrue(old.getFileName().toString().endsWith("-stale.dat"));
        files.write(a, new StashCodec(1, storage(), List.of()));
        files.delete(a);
        Assertions.assertFalse(files.exists(a));
        Assertions.assertTrue(files.archive(a, "x").isEmpty());
    }
}
