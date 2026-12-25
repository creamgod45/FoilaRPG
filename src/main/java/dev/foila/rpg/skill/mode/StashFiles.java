package dev.foila.rpg.skill.mode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.UUID;

/**
 * 技能模式背包檔：{@code plugins/FoilaRPG/skillmode/<uuid>.dat}。
 *
 * <p>進入技能模式前先寫好這個檔（先寫暫存檔、強制寫入磁碟，再原子改名），寫成功才清空背包；
 * 離開時把背包還原、立即寫入玩家存檔，成功後才刪掉這個檔。所以任何時候當機，物品一定在「玩家存檔」或「這個檔」裡。
 * 用不到的舊檔不直接刪，搬到 {@code skillmode/old/} 留底。
 */
public final class StashFiles {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path dir;

    public StashFiles(Path dir) {
        this.dir = dir;
    }

    public Path dir() {
        return dir;
    }

    public Path fileOf(UUID uuid) {
        return dir.resolve(uuid + ".dat");
    }

    public boolean exists(UUID uuid) {
        return Files.exists(fileOf(uuid));
    }

    /** 原子寫入（失敗時舊檔不受影響）。 */
    public void write(UUID uuid, StashCodec stash) throws IOException {
        Files.createDirectories(dir);
        Path target = fileOf(uuid);
        Path tmp = dir.resolve(uuid + ".dat.tmp");
        byte[] data = stash.encode();
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ch.write(java.nio.ByteBuffer.wrap(data));
            ch.force(true);
        }
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public Optional<StashCodec> read(UUID uuid) throws IOException {
        Path f = fileOf(uuid);
        if (!Files.exists(f)) {
            return Optional.empty();
        }
        return Optional.of(StashCodec.decode(Files.readAllBytes(f)));
    }

    /** 已經還原並寫進玩家存檔：刪掉。 */
    public void delete(UUID uuid) throws IOException {
        Files.deleteIfExists(fileOf(uuid));
    }

    /** 用不到的檔（或讀不出來的檔）搬到 old/ 留底，回傳新位置。 */
    public Optional<Path> archive(UUID uuid, String reason) throws IOException {
        Path f = fileOf(uuid);
        if (!Files.exists(f)) {
            return Optional.empty();
        }
        Path old = dir.resolve("old");
        Files.createDirectories(old);
        Path to = old.resolve(uuid + "-" + LocalDateTime.now().format(STAMP) + "-" + reason + ".dat");
        Files.move(f, to, StandardCopyOption.REPLACE_EXISTING);
        return Optional.of(to);
    }
}
