import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import sk.homebanklogger.core.*;

public class WalletPreviewCacheRegression {
    public static void main(String[] args) throws Exception {
        var date = LocalDate.of(2026, 12, 8);
        var julian = HomeBankDate.INSTANCE.toJulianDay(date);
        var xml = "<homebank v=\"1.6\" d=\"51002\">"
            + "<account key=\"1\" name=\"Cash\" initial=\"100\"/>"
            + "<ope account=\"1\" date=\"" + julian + "\" amount=\"-10\" wording=\"\u017e\"/>"
            + "</homebank>";
        var source = ConflictJournal.INSTANCE.snapshot("test", xml.getBytes(StandardCharsets.UTF_8));
        var wallet = HomeBankXml.INSTANCE.parse(xml, date.minusDays(1));
        var bytes = new ByteArrayOutputStream();
        WalletPreviewCache.INSTANCE.write(new DataOutputStream(bytes), source, wallet, wallet.getAccounts());
        var cached = WalletPreviewCache.INSTANCE.read(
            new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), source, date);
        if (cached == null || cached.getHasDocument()
            || cached.getAccounts().get(0).getBalances().getToday() != 90
            || !cached.getTransactions().get(0).getMemo().equals("\u017e")) {
            throw new AssertionError("Cache did not restore data and recompute today's balance");
        }
        var modified = new FileSnapshot(source.getUri(), source.getByteCount(), "different");
        if (WalletPreviewCache.INSTANCE.read(
            new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), modified, date) != null) {
            throw new AssertionError("Cache accepted another source hash");
        }
        var invalidVersion = bytes.toByteArray();
        invalidVersion[3]++;
        if (WalletPreviewCache.INSTANCE.read(
            new DataInputStream(new ByteArrayInputStream(invalidVersion)), source, date) != null) {
            throw new AssertionError("Cache accepted another format version");
        }
    }
}
