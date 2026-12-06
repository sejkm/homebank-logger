import java.time.LocalDate;
import org.w3c.dom.Node;
import sk.homebanklogger.core.HomeBankWallet;
import sk.homebanklogger.core.HomeBankXml;
import sk.homebanklogger.core.Transaction;

public final class MoveTransactionRegression {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        for (String gap : new String[] {"", "\n  "}) {
            String xml = "<homebank v=\"1.6\" d=\"51002\"><account key=\"1\" name=\"Test\"/>"
                + "<ope account=\"1\" date=\"2460000\" amount=\"-1\" wording=\"same\"/>" + gap
                + "<ope account=\"1\" date=\"2460000\" amount=\"-1\" wording=\"same\"/>" + gap
                + "<ope account=\"1\" date=\"2460000\" amount=\"-2\" wording=\"new\"/></homebank>";
            HomeBankWallet wallet = HomeBankXml.INSTANCE.parse(xml, LocalDate.now());
            Node savedNode = wallet.getDocument().getElementsByTagName("ope").item(1);
            Transaction saved = wallet.getTransactions().get(1);
            Transaction moved = HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, saved, -1);
            check(moved != null && moved.getOrdinal() == 2, "Move up returns the actual moved node");
            check(wallet.getDocument().getElementsByTagName("ope").item(2) == savedNode, "Saved node moved up");
            HomeBankWallet restored = HomeBankXml.INSTANCE.parse(HomeBankXml.INSTANCE.serialize(wallet), LocalDate.now());
            check(restored.getTransactions().get(1).getMemo().equals("new"), "Recovery position follows new transaction");
            moved = HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, moved, 1);
            check(moved != null && moved.getOrdinal() == 1, "Move down restores order");
            check(wallet.getDocument().getElementsByTagName("ope").item(1) == savedNode, "Original node restored");
            moved = HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, moved, 1);
            check(moved != null && moved.getOrdinal() == 0, "Identical transactions retain node identity");
            check(HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, moved, 1) == null, "Boundary is a no-op");
            Transaction added = HomeBankXml.INSTANCE.addTransaction(wallet, wallet.getTransactions().get(0));
            Node addedNode = wallet.getDocument().getElementsByTagName("ope").item(3);
            String beforeMove = HomeBankXml.INSTANCE.stateFingerprint(wallet);
            var snapshot = HomeBankXml.INSTANCE.recoverySnapshot(wallet);
            Transaction addedMoved = HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, added, 1);
            check(addedMoved != null && wallet.getDocument().getElementsByTagName("ope").item(2) == addedNode, "Unsaved duplicate retains identity");
            check(addedMoved.getOrdinal() == 2, "Unsaved item moved below a saved item");
            check(beforeMove.equals(HomeBankXml.INSTANCE.stateFingerprint(snapshot)),
                "Queued recovery snapshot remains unchanged after another move");
            check(!beforeMove.equals(HomeBankXml.INSTANCE.stateFingerprint(wallet)),
                "Live wallet reflects the move before recovery is written");
            addedMoved = HomeBankXml.INSTANCE.moveTransactionInAccount(wallet, addedMoved, -1);
            check(addedMoved != null && addedMoved.getOrdinal() == 3, "Unsaved item returned to original position");
            check(beforeMove.equals(HomeBankXml.INSTANCE.stateFingerprint(wallet)), "Undoing move restores saved-state fingerprint");
            HomeBankWallet recovery = HomeBankXml.INSTANCE.parse(HomeBankXml.INSTANCE.serialize(wallet), LocalDate.now());
            check(recovery.getTransactions().get(3).getMemo().equals(added.getMemo()), "Unsaved item remains at recovery position");
        }
        System.out.println("PASS: adjacent moves, saved/unsaved duplicates, recovery order, boundaries, undo fingerprint");
    }
}
