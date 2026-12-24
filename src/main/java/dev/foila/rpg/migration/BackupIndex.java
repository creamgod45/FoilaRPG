package dev.foila.rpg.migration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * 備份清單：每次備份在 {@code backup-index.tsv} 附加一列（Tab 分隔、UTF-8、第一列是欄名），
 * 方便直接用試算表或 grep 查閱。也提供 SHA-256 工具。
 */
public final class BackupIndex {

    private final Path file;
    private final List<String> columns;

    public BackupIndex(Path file, List<String> columns) {
        this.file = file;
        this.columns = List.copyOf(columns);
    }

    public Path file() {
        return file;
    }

    /** 附加一列；值裡的 Tab 與換行會換成空白。 */
    public synchronized void append(List<String> values) throws IOException {
        if (values.size() != columns.size()) {
            throw new IllegalArgumentException("欄位數不符：" + values.size() + " ≠ " + columns.size());
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        StringBuilder sb = new StringBuilder();
        if (!Files.exists(file)) {
            sb.append(String.join("\t", columns)).append('\n');
        }
        sb.append(String.join("\t", values.stream().map(v -> v == null ? "" : v.replaceAll("[\\t\\r\\n]", " ")).toList()))
                .append('\n');
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public static String sha256(Path path) throws IOException {
        try (InputStream in = new DigestInputStream(Files.newInputStream(path), digest())) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
        }
    }

    public static String sha256(String text) {
        return HexFormat.of().formatHex(digest().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 不支援 SHA-256", ex);
        }
    }
}
