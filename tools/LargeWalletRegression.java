import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import sk.homebanklogger.core.HomeBankXml;

public final class LargeWalletRegression {
    public static void main(String[] args) throws Exception {
        String xml = Files.readString(Path.of(args[0]));
        long start = System.nanoTime();
        var wallet = HomeBankXml.INSTANCE.parse(xml, LocalDate.now());
        String fingerprint = HomeBankXml.INSTANCE.stateFingerprint(wallet);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(fingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        if (args.length > 1 && !hash.equals(args[1])) throw new AssertionError("Fingerprint semantics changed");
        System.out.println("FINGERPRINT " + hash);
        String again = HomeBankXml.INSTANCE.stateFingerprint(wallet);
        if (!fingerprint.equals(again)) throw new AssertionError("Unstable fingerprint");
        var restored = HomeBankXml.INSTANCE.parse(HomeBankXml.INSTANCE.serialize(wallet), LocalDate.now());
        if (!fingerprint.equals(HomeBankXml.INSTANCE.stateFingerprint(restored)))
            throw new AssertionError("Fingerprint changed after save/reload");
        System.out.printf("PASS: %d transactions, fingerprint stable across save/reload, %.2f s total%n",
            wallet.getTransactions().size(), (System.nanoTime() - start) / 1e9);
    }
}
