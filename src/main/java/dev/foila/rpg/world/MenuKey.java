package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Shift+F（蹲下按副手鍵）開玩家選單：每種世界模式各自要執行的指令（config.yml 的 {@code world-modes.menu-key}）。
 *
 * <p>指令寫法：{@code "player: cm"} 以玩家身分執行（玩家要有那個指令的權限）；{@code "console: zm open player_main %player%"}
 * 由主控台執行。{@code %player%} 換成玩家名稱。沒寫前綴當作 player。空字串 = 這個模式不處理（照原版交換主副手）。
 *
 * @param enabled  是否啟用（關閉時 Shift+F 完全照原版，或交給別的插件）
 * @param commands 模式 → 指令
 * @param ignoreGameModes 這些遊戲模式（Bukkit GameMode 名稱）不開選單，Shift+F 照原版交換主副手（預設創造、觀察者）
 */
public record MenuKey(boolean enabled, Map<WorldMode, Command> commands, java.util.Set<String> ignoreGameModes) {

    public MenuKey(boolean enabled, Map<WorldMode, Command> commands) {
        this(enabled, commands, dev.foila.rpg.config.IgnoredGameModes.DEFAULTS);
    }

    /** 這個遊戲模式（{@code GameMode.name()}）要不要處理 Shift+F。 */
    public boolean gameModeAllowed(String gameMode) {
        return !ignoreGameModes.contains(gameMode);
    }

    /** 一條指令。 */
    public record Command(boolean console, String command) {
        public Command {
            command = command == null ? "" : command.trim();
            if (command.startsWith("/")) {
                command = command.substring(1).trim();
            }
        }

        /** 解析 {@code "player: cm"}、{@code "console: zm open x %player%"}、{@code "cm"}（= player）。 */
        public static Command parse(String raw) {
            String s = raw == null ? "" : raw.trim();
            int colon = s.indexOf(':');
            if (colon > 0) {
                String who = s.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT);
                if (who.equals("console") || who.equals("player")) {
                    return new Command(who.equals("console"), s.substring(colon + 1));
                }
            }
            return new Command(false, s);
        }

        /** 換掉 %player% 後的指令（玩家名稱只有英數與底線）。 */
        public String forPlayer(String playerName) {
            return command.replace("%player%", playerName);
        }

        @Override
        public String toString() {
            return (console ? "console: " : "player: ") + command;
        }
    }

    /** 預設：城市開 /cm（zMenu 城市選單），RPG 世界由主控台開 zMenu 的 player_main。 */
    public static final MenuKey DEFAULTS = new MenuKey(true, Map.of(
            WorldMode.CITY, Command.parse("player: cm"),
            WorldMode.RPG, Command.parse("console: zm open player_main %player%")));

    public MenuKey {
        EnumMap<WorldMode, Command> m = new EnumMap<>(WorldMode.class);
        if (commands != null) {
            m.putAll(commands);
        }
        commands = Collections.unmodifiableMap(m);
        ignoreGameModes = ignoreGameModes == null ? dev.foila.rpg.config.IgnoredGameModes.DEFAULTS
                : java.util.Set.copyOf(ignoreGameModes);
    }

    /** 這個模式要執行的指令；沒設定或空字串時 empty（不處理）。 */
    public Optional<Command> commandFor(WorldMode mode) {
        Command c = commands.get(mode);
        return c == null || c.command().isEmpty() ? Optional.empty() : Optional.of(c);
    }
}
