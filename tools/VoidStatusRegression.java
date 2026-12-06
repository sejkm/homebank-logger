import java.time.LocalDate;
import sk.homebanklogger.core.HomeBankXml;
import sk.homebanklogger.core.HomeBankWallet;

public final class VoidStatusRegression {
    public static void main(String[] args) {
        String input = "<?xml version=\"1.0\"?><homebank v=\"1.4\" d=\"051002\">"
            + "<account key=\"1\" flags=\"2\"/>"
            + "<ope date=\"2460000\" account=\"1\" amount=\"-1\" st=\"3\"/>"
            + "<ope date=\"2460000\" account=\"1\" amount=\"-2\" flags=\"32\"/>"
            + "</homebank>";
        HomeBankWallet wallet = HomeBankXml.INSTANCE.parse(input, LocalDate.now());
        for (int pass = 0; pass < 3; pass++) {
            wallet = HomeBankXml.INSTANCE.parse(HomeBankXml.INSTANCE.serialize(wallet), LocalDate.now());
            HomeBankXml.INSTANCE.updateTransaction(wallet, wallet.getTransactions().get(0), wallet.getTransactions().get(0));
            String output = HomeBankXml.INSTANCE.serialize(wallet);
            // Match HomeBank hb_xml_get_version's bounded text scans.
            if (output.substring(0, Math.min(50, output.length())).indexOf("<homebank v=") < 0)
                throw new AssertionError("HomeBank cannot detect file version: " + output.substring(0, 90));
            int dataStart = output.indexOf("d=", 13);
            if (dataStart < 0 || dataStart >= 63 || !output.startsWith("d=\"051002\"", dataStart))
                throw new AssertionError("HomeBank cannot detect data version");
            if (wallet.getTransactions().get(0).getStatus() != 3)
                throw new AssertionError("Void lost");
            if (wallet.getTransactions().get(1).getFlags() != 32)
                throw new AssertionError("Reminder changed");
            if (!output.contains("flags=\"2\"")) throw new AssertionError("Account flags changed");
        }
        System.out.println("PASS: HomeBank version detection, Void edit/save/reload, reminder and account flags");
    }
}
