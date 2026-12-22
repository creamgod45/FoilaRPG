package dev.foila.rpg.economy.cmi;

import dev.foila.rpg.economy.EconomyRepository;
import dev.foila.rpg.economy.Money;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 把 {@link CmiImportPlan} 寫進 FoilaRPG 的經濟資料表。每位玩家一個資料庫交易：
 * 交易紀錄（原因 {@link #REASON}、來源 CMI、固定的 txId）加上餘額，已匯入過的玩家直接略過。
 *
 * <p>只能在沒有任何經濟帳戶載入到記憶體時執行（沒有玩家在線上、經濟服務閒置），
 * 呼叫端負責檢查並在執行期間擋住登入。
 */
public final class CmiImporter {

    public static final String REASON = "cmi_import";
    public static final String SOURCE = "CMI";

    private CmiImporter() {
    }

    /** dry run 的結果。 */
    public record Preview(int toImport, int alreadyImported, long toImportCents, int playersWithBalance) {
    }

    /** 實際匯入的結果。 */
    public record Result(int imported, int alreadyImported, long importedCents, List<String> failures) {
    }

    /** 不寫入：查出哪些已匯入過、要匯入的玩家中有幾位在目標貨幣已有餘額（匯入是加上去，不是覆蓋）。 */
    public static Preview preview(Connection conn, CmiImportPlan plan, String currency) throws SQLException {
        Set<UUID> done = existingTx(conn, plan);
        int already = 0;
        long cents = 0;
        List<UUID> pending = new ArrayList<>();
        for (CmiImportPlan.Item it : plan.items()) {
            if (done.contains(it.txId())) {
                already++;
            } else {
                cents += it.cents();
                pending.add(it.player());
            }
        }
        int withBalance = 0;
        if (!pending.isEmpty()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM foila_economy_account WHERE currency = ? AND balance_cents > 0 AND uuid = ANY (?)")) {
                ps.setString(1, currency);
                ps.setArray(2, conn.createArrayOf("uuid", pending.toArray()));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    withBalance = rs.getInt(1);
                }
            }
        }
        return new Preview(plan.items().size() - already, already, cents, withBalance);
    }

    /**
     * 逐位玩家匯入，並把每位的結果寫進報表（TSV：uuid、名稱、CMI 餘額、分、結果）。
     * 單一玩家失敗不影響其他人；失敗的會列在結果裡，修正後重新執行即可（已匯入的會自動略過）。
     */
    public static Result apply(Connection conn, CmiImportPlan plan, String currency, Path report)
            throws SQLException, IOException {
        Files.createDirectories(report.getParent());
        List<String> lines = new ArrayList<>();
        lines.add("uuid\tname\tcmi_balance\tcents\tresult");
        int imported = 0;
        int already = 0;
        long cents = 0;
        List<String> failures = new ArrayList<>();
        for (CmiImportPlan.Item it : plan.items()) {
            String result;
            try {
                EconomyRepository.ImportResult r = EconomyRepository.importCreditBlocking(conn, it.player(), currency,
                        it.cents(), it.txId(), REASON, SOURCE);
                if (r == EconomyRepository.ImportResult.IMPORTED) {
                    imported++;
                    cents += it.cents();
                    result = "imported";
                } else {
                    already++;
                    result = "already";
                }
            } catch (SQLException | RuntimeException ex) {
                failures.add(it.player() + "（" + it.name() + "）：" + ex.getMessage());
                result = "failed: " + String.valueOf(ex.getMessage()).replace('\t', ' ').replace('\n', ' ');
            }
            lines.add(it.player() + "\t" + clean(it.name()) + "\t" + it.cmiBalance() + "\t" + it.cents() + "\t" + result);
        }
        for (CmiImportPlan.Skip s : plan.skipped()) {
            lines.add(clean(s.rawUuid()) + "\t" + clean(s.name()) + "\t\t\tskipped: " + s.reason());
        }
        Files.write(report, lines, StandardCharsets.UTF_8);
        return new Result(imported, already, cents, failures);
    }

    /** 顯示用金額。 */
    public static String money(long cents) {
        return Money.format(cents, "", "").trim();
    }

    private static Set<UUID> existingTx(Connection conn, CmiImportPlan plan) throws SQLException {
        Set<UUID> out = new HashSet<>();
        if (plan.items().isEmpty()) {
            return out;
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT tx_id FROM foila_economy_ledger WHERE tx_id = ANY (?)")) {
            Array ids = conn.createArrayOf("uuid", plan.items().stream().map(CmiImportPlan.Item::txId).toArray());
            ps.setArray(1, ids);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getObject(1, UUID.class));
                }
            }
        }
        return out;
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }
}
