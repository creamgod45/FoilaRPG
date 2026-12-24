package dev.foila.rpg.inventory;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

class SnapshotCodecTest {

    private static GroupSnapshot full() {
        return new GroupSnapshot("city", 1234567890123L, EnumSet.allOf(InventoryAspect.class),
                List.of(new byte[]{1, 2, 3}, new byte[0], new byte[]{9}),
                List.of(new byte[0], new byte[]{7, 7}),
                new GroupSnapshot.Experience(30, 0.25f, 1395),
                17.5,
                new GroupSnapshot.Food(18, 3.5f, 1.25f),
                List.of(new GroupSnapshot.Effect("minecraft:speed", -1, 1, false, true, true),
                        new GroupSnapshot.Effect("minecraft:regeneration", 200, 0, true, false, false)));
    }

    @Test
    void roundTripKeepsEverything() {
        GroupSnapshot s = full();
        byte[] data = SnapshotCodec.encode(s);
        Assertions.assertTrue(s.sameContent(SnapshotCodec.decode(data)));
        Assertions.assertEquals(1234567890123L, SnapshotCodec.peekRevision(data));
    }

    @Test
    void onlySelectedAspectsAreStored() {
        GroupSnapshot s = new GroupSnapshot("rpg", 5, Set.of(InventoryAspect.INVENTORY),
                List.of(new byte[]{4}), null, null, null, null, null);
        GroupSnapshot back = SnapshotCodec.decode(SnapshotCodec.encode(s));
        Assertions.assertEquals(Set.of(InventoryAspect.INVENTORY), back.aspects());
        Assertions.assertNull(back.health());
        Assertions.assertTrue(s.sameContent(back));
    }

    @Test
    void unknownSectionsFromNewerVersionsAreSkipped() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(SnapshotCodec.MAGIC);
        out.writeShort(SnapshotCodec.FORMAT);
        out.writeLong(9);
        out.writeUTF("rpg");
        out.writeInt(2);
        out.writeUTF("future-thing");
        out.writeInt(3);
        out.write(new byte[]{1, 2, 3});
        out.writeUTF("health");
        out.writeInt(8);
        out.writeDouble(12.0);
        GroupSnapshot s = SnapshotCodec.decode(bytes.toByteArray());
        Assertions.assertEquals(Set.of(InventoryAspect.HEALTH), s.aspects());
        Assertions.assertEquals(12.0, s.health(), 1e-9);
    }

    @Test
    void corruptDataIsRejected() {
        byte[] data = SnapshotCodec.encode(full());
        byte[] cut = java.util.Arrays.copyOf(data, data.length - 5);
        Assertions.assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(cut));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(new byte[]{1, 2, 3, 4, 5, 6, 7}));
        byte[] wrongFormat = data.clone();
        wrongFormat[5] = 99;
        Assertions.assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(wrongFormat));
    }

    @Test
    void aspectKeysAcceptUnderscoresAndCase() {
        Assertions.assertEquals(InventoryAspect.ENDER_CHEST, InventoryAspect.fromKey(" Ender_Chest ").orElseThrow());
        Assertions.assertTrue(InventoryAspect.fromKey("armor").isEmpty());
    }
}
