import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import sk.homebanklogger.core.*;

public final class StoredFilterRegression {
    static boolean legacyCategory(StoredFilterGroup group, int category) {
        Set<Integer> keys = new HashSet<>();
        for (String part : group.getValues().split(",")) {
            try { keys.add(Integer.parseInt(part)); } catch (NumberFormatException ignored) { }
        }
        return group.getOption() == 0 || (group.getOption() == 1) == keys.contains(category);
    }
    public static void main(String[] args) throws Exception {
        var wallet = HomeBankXml.INSTANCE.parse(Files.readString(Path.of(args[0])), LocalDate.now());
        long checks = 0;
        long start = System.nanoTime();
        for (var filter : wallet.getFilters()) {
            var group = filter.getCategory();
            if (group.getIntegerValues() != group.getIntegerValues()) throw new AssertionError("Category set not cached");
            for (var txn : wallet.getTransactions()) {
                if (txn.getSplits().isEmpty()) {
                    if (legacyCategory(group, txn.getCategoryKey()) != StoredFilterMatcher.INSTANCE.matchesCategory(filter, txn.getCategoryKey()))
                        throw new AssertionError("Category match changed");
                    checks++;
                } else for (var split : txn.getSplits()) {
                    if (legacyCategory(group, split.getCategoryKey()) != StoredFilterMatcher.INSTANCE.matchesCategory(filter, split.getCategoryKey()))
                        throw new AssertionError("Split category match changed");
                    checks++;
                }
            }
        }
        for (int option = 0; option <= 2; option++) {
            var group = new StoredFilterGroup(option, "1,3,5,invalid");
            var none = new StoredFilterGroup(0, "");
            var filter = new StoredFilter(999, "Test", none, none, group, none, none, none, none, none, none);
            for (int key = 0; key < 7; key++)
                if (legacyCategory(group, key) != StoredFilterMatcher.INSTANCE.matchesCategory(filter, key))
                    throw new AssertionError("Include/exclude/disabled semantics changed");
        }
        System.out.printf("PASS: %,d real category/split matches unchanged; include/exclude/disabled checked; cached sets reused (%.2f s)%n",
            checks, (System.nanoTime() - start) / 1e9);
    }
}
