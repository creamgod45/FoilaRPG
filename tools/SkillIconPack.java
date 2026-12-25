import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 把技能圖示打包成材質包補充包（overlay zip），給 MergePack（tools\add-overlay.ps1）合併進伺服器材質包。
 *
 * <pre>
 * java SkillIconPack.java &lt;skill-icons.yml&gt; &lt;圖片資料夾&gt; [輸出 zip]
 *   例：java tools\SkillIconPack.java plugins\FoilaRPG\skill-icons.yml tools\skill-icons\textures tools\foilarpg-skills-overlay.zip
 * </pre>
 *
 * 圖片資料夾放 &lt;技能 id&gt;.png、mode_item.png（第 9 格技能模式物品）、empty_slot.png（空格）；
 * 正方形 16～512 像素的 PNG。編號照 skill-icons.yml（mode-item、empty-slot、skills 底下的「技能 id: 編號」）。
 * 沒有圖片的技能會略過（遊戲裡顯示材質原本的樣子）並列出來。
 *
 * 產生的內容：
 * <ul>
 *   <li>assets/minecraft/items/&lt;材質&gt;.json：依 custom_model_data 分派（1.21.4 起的遊戲端）。</li>
 *   <li>assets/minecraft/models/item/&lt;材質&gt;.json：舊版 overrides（1.21～1.21.3 遊戲端經 ViaVersion 進來時用）。</li>
 *   <li>assets/foilarpg/models/item/skill/*.json 與 assets/foilarpg/textures/item/skill/*.png。</li>
 * </ul>
 * 只用 JDK，不需要其他套件。
 */
public final class SkillIconPack {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("用法：java SkillIconPack.java <skill-icons.yml> <圖片資料夾> [輸出 zip]");
            System.exit(2);
        }
        Path yml = Paths.get(args[0]);
        Path dir = Paths.get(args[1]);
        Path out = Paths.get(args.length > 2 ? args[2] : "foilarpg-skills-overlay.zip");
        if (!out.getFileName().toString().contains("overlay")) {
            fail("輸出檔名要含 overlay（MergePack 只找 *overlay*.zip）：" + out);
        }
        Config cfg = parse(Files.readAllLines(yml, StandardCharsets.UTF_8));
        String mat = cfg.material.toLowerCase(Locale.ROOT);

        // 編號 → 模型名稱（skill/<名稱>）
        Map<Integer, String> entries = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        Map<String, byte[]> textures = new LinkedHashMap<>();
        addEntry(cfg.modeItem, "mode_item", dir, entries, textures, missing);
        addEntry(cfg.emptySlot, "empty_slot", dir, entries, textures, missing);
        for (Map.Entry<String, Integer> e : cfg.skills.entrySet()) {
            addEntry(e.getValue(), e.getKey(), dir, entries, textures, missing);
        }
        if (entries.isEmpty()) {
            fail("一張圖片都沒有找到：" + dir.toAbsolutePath());
        }
        List<Integer> nums = new ArrayList<>(entries.keySet());
        nums.sort(Integer::compare);

        StringBuilder modern = new StringBuilder();
        modern.append("{\n  \"model\": {\n    \"type\": \"minecraft:range_dispatch\",\n")
                .append("    \"property\": \"minecraft:custom_model_data\",\n")
                .append("    \"fallback\": {\"type\": \"minecraft:model\", \"model\": \"minecraft:item/").append(mat).append("\"},\n")
                .append("    \"entries\": [\n");
        StringBuilder legacy = new StringBuilder();
        legacy.append("{\n  \"parent\": \"minecraft:item/generated\",\n  \"textures\": {\"layer0\": \"minecraft:item/")
                .append(mat).append("\"},\n  \"overrides\": [\n");
        for (int i = 0; i < nums.size(); i++) {
            int n = nums.get(i);
            String model = "foilarpg:item/skill/" + entries.get(n);
            String comma = i + 1 < nums.size() ? "," : "";
            modern.append("      {\"threshold\": ").append(n).append(", \"model\": {\"type\": \"minecraft:model\", \"model\": \"")
                    .append(model).append("\"}}").append(comma).append('\n');
            legacy.append("    {\"predicate\": {\"custom_model_data\": ").append(n).append("}, \"model\": \"")
                    .append(model).append("\"}").append(comma).append('\n');
        }
        modern.append("    ]\n  }\n}\n");
        legacy.append("  ]\n}\n");

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("assets/minecraft/items/" + mat + ".json", modern.toString().getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/models/item/" + mat + ".json", legacy.toString().getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, byte[]> t : textures.entrySet()) {
            String name = t.getKey();
            files.put("assets/foilarpg/models/item/skill/" + name + ".json", ("{\n  \"parent\": \"minecraft:item/generated\",\n"
                    + "  \"textures\": {\"layer0\": \"foilarpg:item/skill/" + name + "\"}\n}\n").getBytes(StandardCharsets.UTF_8));
            files.put("assets/foilarpg/textures/item/skill/" + name + ".png", t.getValue());
        }
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        try (OutputStream os = Files.newOutputStream(out); ZipOutputStream zip = new ZipOutputStream(os)) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                ZipEntry ze = new ZipEntry(f.getKey());
                ze.setTime(946684800000L); // 固定時間：內容相同時 zip 也相同
                zip.putNextEntry(ze);
                zip.write(f.getValue());
                zip.closeEntry();
            }
        }
        System.out.println("產生 " + out + "：材質 " + mat + "，" + entries.size() + " 個圖示（編號 " + nums.get(0) + "～"
                + nums.get(nums.size() - 1) + "）");
        if (!missing.isEmpty()) {
            System.out.println("沒有圖片、略過的：" + String.join("、", missing));
        }
    }

    private static void addEntry(int n, String name, Path dir, Map<Integer, String> entries, Map<String, byte[]> textures,
                                 List<String> missing) throws IOException {
        if (!name.matches("[a-z0-9_.-]+")) {
            fail("名稱只能用小寫英文、數字、底線、點、減號：" + name);
        }
        Path png = dir.resolve(name + ".png");
        if (!Files.exists(png)) {
            missing.add(name);
            return;
        }
        byte[] data = Files.readAllBytes(png);
        BufferedImage img = ImageIO.read(new java.io.ByteArrayInputStream(data));
        if (img == null) {
            fail(png + " 不是 PNG 圖片");
        }
        if (img.getWidth() != img.getHeight() || img.getWidth() < 16 || img.getWidth() > 512) {
            fail(png + " 要是正方形、16～512 像素（現在 " + img.getWidth() + "×" + img.getHeight() + "）");
        }
        String prev = entries.putIfAbsent(n, name);
        if (prev != null) {
            fail("編號 " + n + " 重複：" + prev + " 和 " + name);
        }
        textures.put(name, data);
    }

    private static final class Config {
        String material = "KNOWLEDGE_BOOK";
        int modeItem = 31000;
        int emptySlot = 31001;
        final Map<String, Integer> skills = new LinkedHashMap<>();
    }

    /** 只讀 skill-icons.yml 用到的幾個鍵（不需要 YAML 函式庫）。 */
    static Config parse(List<String> lines) {
        Config c = new Config();
        boolean inSkills = false;
        for (String raw : lines) {
            String line = stripComment(raw);
            if (line.isBlank()) {
                continue;
            }
            boolean indented = Character.isWhitespace(line.charAt(0));
            String t = line.trim();
            int colon = t.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = t.substring(0, colon).trim();
            String value = t.substring(colon + 1).trim();
            if (!indented) {
                inSkills = key.equals("skills");
                switch (key) {
                    case "material" -> c.material = unquote(value);
                    case "mode-item" -> c.modeItem = Integer.parseInt(value);
                    case "empty-slot" -> c.emptySlot = Integer.parseInt(value);
                    default -> {
                    }
                }
            } else if (inSkills && !value.isEmpty()) {
                try {
                    c.skills.put(unquote(key), Integer.parseInt(value));
                } catch (NumberFormatException ex) {
                    fail("skills." + key + " 的編號不是整數：" + value);
                }
            }
        }
        return c;
    }

    private static String stripComment(String s) {
        int i = s.indexOf('#');
        return i < 0 ? s : s.substring(0, i);
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void fail(String msg) {
        System.err.println("錯誤：" + msg);
        System.exit(1);
    }
}
