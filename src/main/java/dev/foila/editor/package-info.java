/**
 * 共用編輯器函式庫（設計文件「共用編輯器函式庫」）。
 *
 * <p>給自製外掛共用的遊戲內編輯器元件：GUI 選單框架（按鈕、分頁、返回上一層）、聊天室文字擷取輸入、
 * 確認視窗、欄位元件（文字、數值、是非、從清單選擇、拿手上物品），配色、音效與繁中訊息一致。
 *
 * <p>目前放在 FoilaRPG 裡的獨立套件，<b>不依賴 {@code dev.foila.rpg} 的任何類別</b>，之後可以原封不動搬成
 * 自己的外掛（需要先開新的 repo）。使用方式：
 * <pre>
 * Editors editors = Editors.install(plugin);          // onEnable 一次
 * Menu menu = Menu.builder("技能樹", 6)
 *         .button(10, Icons.of(Material.IRON_SWORD, "重擊", "說明"), click -> ...)
 *         .build();
 * editors.open(player, menu);
 * editors.prompt(player, Fields.number("冷卻秒數", 0, 600, 5), value -> ...);
 * editors.confirm(player, "確定刪除？", () -> ...);
 * </pre>
 *
 * <p>Folia：選單的開啟與點擊一律在玩家自己的實體執行緒上處理；聊天事件在非同步執行緒觸發，
 * 函式庫統一切回玩家的排程器再呼叫你的程式，使用的外掛不用自己處理。
 *
 * <p>版本：{@link Editors#API_VERSION}（語意化版本；要移除的介面先標為棄用一個版本）。
 */
package dev.foila.editor;
