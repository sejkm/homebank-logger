import java.time.LocalDate;
import sk.homebanklogger.core.HomeBankXml;
import sk.homebanklogger.core.SplitGrouping;

public final class HiddenCategoriesRegression {
    public static void main(String[] args) {
        var wallet = HomeBankXml.INSTANCE.parse("""
            <homebank v="1.6" d="051002">
              <account key="1"/>
              <pay key="1" name="Shop"/>
              <cat key="1" name="Visible"/>
              <cat key="2" name="Hidden" flags="258"/>
              <cat key="3" name="Child" parent="2"/>
              <cat key="4" name="Hidden child" parent="1" flags="256"/>
              <ope date="739000" amount="-1" account="1" payee="1" category="1" wording="Tea"/>
              <ope date="739001" amount="-1" account="1" payee="1" category="2" wording="Tea"/>
              <ope date="739002" amount="-1" account="1" payee="1" category="3" wording="Coffee"/>
            </homebank>
            """, LocalDate.now());
        var offered = wallet.offeredCategories();
        if (offered.size() != 1 || offered.get(0).getKey() != 1)
            throw new AssertionError("Hidden category or child offered");
        if (wallet.category(2) == null || wallet.category(3) == null)
            throw new AssertionError("Historical category lost");
        if (SplitGrouping.INSTANCE.inferCategoryForItem(wallet, 1, "Tea").getCategoryKey() != 1)
            throw new AssertionError("Newest hidden match prevented visible fallback");
        if (SplitGrouping.INSTANCE.inferCategoryForItem(wallet, 1, "Coffee").getCategoryKey() != 0)
            throw new AssertionError("Hidden child assigned");
        System.out.println("PASS: hidden categories excluded from offers and receipt inference, retained in history");
    }
}
