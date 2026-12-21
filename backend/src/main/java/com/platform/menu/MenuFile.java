package com.platform.menu;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.menu.MenuData.ImportResult;
import com.platform.menu.MenuData.Item;
import com.platform.menu.MenuData.ItemInput;
import com.platform.menu.MenuData.Problem;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Service;

/** The menu as a spreadsheet. Prices are in rupees there, because people edit it by hand. */
@Service
class MenuFile {
    private static final String[] COLUMNS = {"category", "name", "description", "diet", "price", "gst", "visible"};
    private static final Set<String> DIETS = Set.of("VEG", "NON_VEG", "EGG", "VEGAN");
    private static final int MOST_ROWS = 2000;
    private final TenantTransactions transactions;
    private final MenuReader reader;
    private final MenuEditor editor;
    private final CategoryRepository categories;
    private final ItemRepository items;

    MenuFile(TenantTransactions transactions, MenuReader reader, MenuEditor editor, CategoryRepository categories, ItemRepository items) {
        this.transactions = transactions;
        this.reader = reader;
        this.editor = editor;
        this.categories = categories;
        this.items = items;
    }

    String export(Actor actor) {
        return transactions.in(actor.tenant(), () -> {
            Map<UUID, String> names = categories.findAll().stream().collect(Collectors.toMap(c -> c.id, c -> c.name));
            StringWriter out = new StringWriter();
            try (CSVPrinter csv = new CSVPrinter(out, CSVFormat.RFC4180.builder().setHeader(COLUMNS).get())) {
                for (Item i : reader.items()) {
                    csv.printRecord(safe(names.get(i.categoryId())), safe(i.name()), safe(i.description()), i.diet(), BigDecimal.valueOf(i.price(), 2).toPlainString(), i.taxCode(), i.visible() ? "yes" : "no");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return out.toString();
        });
    }

    /** Matches on category and name. If any row has a problem nothing is saved, so a menu is never half changed. */
    ImportResult load(Actor actor, String text) {
        List<CSVRecord> rows = parse(text);
        List<Problem> problems = new ArrayList<>();
        record Line(int row, String category, String name, String description, String diet, long price, String gst, boolean visible) {}
        List<Line> lines = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CSVRecord r : rows) {
            int row = (int) r.getRecordNumber() + 1; // as a spreadsheet counts, below the headings
            String category = plain(r, "category");
            String name = plain(r, "name");
            String diet = plain(r, "diet").toUpperCase().replace('-', '_').replace(' ', '_');
            Long price = paise(plain(r, "price"));
            String problem = category.isEmpty() || category.length() > 80 ? "Enter a category of up to 80 characters" : name.isEmpty() || name.length() > 120 ? "Enter a name of up to 120 characters"
                    : !DIETS.contains(diet) ? "Diet must be VEG, NON_VEG, EGG or VEGAN" : price == null ? "Price must be a number such as 140 or 140.50"
                    : !seen.add(category.toLowerCase() + "|" + name.toLowerCase()) ? "This item appears twice" : null;
            if (problem != null) {
                problems.add(new Problem(row, problem));
                continue;
            }
            String gst = plain(r, "gst");
            lines.add(new Line(row, category, name, plain(r, "description"), diet, price, gst.isEmpty() ? "RESTAURANT_5" : gst.toUpperCase(), !plain(r, "visible").equalsIgnoreCase("no")));
        }
        if (!problems.isEmpty()) {
            return new ImportResult(0, 0, problems.stream().limit(100).toList());
        }
        class Refused extends RuntimeException {}
        int[] counts = new int[2];
        try {
            transactions.in(actor.tenant(), () -> {
                Map<String, Entities.Category> known = new HashMap<>();
                categories.findAll().forEach(c -> known.put(c.name.toLowerCase(), c));
                Map<String, Entities.Item> existing = new HashMap<>();
                items.findByArchivedAtIsNullOrderByNameAsc().forEach(i -> existing.put(i.categoryId + "|" + i.name.toLowerCase(), i));
                for (Line l : lines) {
                    Entities.Category category = known.computeIfAbsent(l.category().toLowerCase(), k -> {
                        Entities.Category c = new Entities.Category();
                        c.tenantId = actor.tenantId();
                        c.name = l.category();
                        c.position = known.size();
                        return categories.saveAndFlush(c);
                    });
                    Entities.Item item = existing.getOrDefault(category.id + "|" + l.name().toLowerCase(), new Entities.Item());
                    counts[item.isNew() ? 0 : 1]++;
                    try {
                        // Sizes, add-ons, combos, schedules and pictures are not in the file, so null leaves them alone.
                        editor.write(actor, item, new ItemInput(category.id, l.name(), l.description(), null, l.diet(), List.copyOf(item.allergens), l.price(), l.gst(), l.visible(), null, null, null, null, null));
                    } catch (ApiException e) {
                        problems.add(new Problem(l.row(), e.getMessage()));
                    }
                }
                if (!problems.isEmpty()) {
                    throw new Refused();
                }
                editor.changed(actor, actor.tenantId());
                return null;
            });
        } catch (Refused e) {
            return new ImportResult(0, 0, problems.stream().limit(100).toList());
        }
        return new ImportResult(counts[0], counts[1], List.of());
    }

    private static List<CSVRecord> parse(String text) {
        try (var csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreHeaderCase(true).setTrim(true).setIgnoreEmptyLines(true).get().parse(new StringReader(text.startsWith("\uFEFF") ? text.substring(1) : text))) {
            for (String needed : List.of("category", "name", "diet", "price")) {
                if (csv.getHeaderNames().stream().noneMatch(needed::equalsIgnoreCase)) {
                    throw ApiException.field("file", "The first row must name the columns: " + String.join(", ", COLUMNS) + ".");
                }
            }
            List<CSVRecord> rows = csv.getRecords();
            if (rows.isEmpty() || rows.size() > MOST_ROWS) {
                throw ApiException.field("file", rows.isEmpty() ? "The file has no items." : "Import up to 2,000 items at a time.");
            }
            return rows;
        } catch (IOException | UncheckedIOException | IllegalArgumentException e) {
            throw ApiException.field("file", "This is not a CSV file we can read. Export your menu to see the format.");
        }
    }

    private static String plain(CSVRecord r, String column) {
        String value = r.isMapped(column) && r.isSet(column) ? r.get(column) : "";
        return value.startsWith("'") && value.length() > 1 && "=+-@".indexOf(value.charAt(1)) >= 0 ? value.substring(1) : value;
    }

    /** A cell that starts like a formula could run when the file is opened in a spreadsheet. */
    private static String safe(String value) {
        return value != null && !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }

    private static Long paise(String rupees) {
        if (!rupees.matches("\\d{1,7}(\\.\\d{1,2})?")) {
            return null;
        }
        long value = new BigDecimal(rupees).movePointRight(2).longValueExact();
        return value > MenuData.HIGHEST_PRICE ? null : value;
    }
}
