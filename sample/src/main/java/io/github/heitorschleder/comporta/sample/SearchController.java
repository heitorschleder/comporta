package io.github.heitorschleder.comporta.sample;

import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Product search over a fixed sample catalog. Rate limited by the {@code search} rule in application.yml. */
@RestController
class SearchController {

    record Product(String sku, String name, long priceMinor, String currency) {}

    record SearchResponse(String instance, boolean sampleData, List<Product> results) {}

    /** Sample data, not a real catalog. Prices in cents. */
    private static final List<Product> CATALOG = List.of(
            new Product("GR-0001", "Rice, long grain, 5 kg", 2890, "BRL"),
            new Product("GR-0002", "Black beans, 1 kg", 849, "BRL"),
            new Product("GR-0003", "Cassava flour, 500 g", 599, "BRL"),
            new Product("GR-0004", "Ground coffee, 500 g", 1990, "BRL"),
            new Product("GR-0005", "Sugar, refined, 1 kg", 459, "BRL"),
            new Product("GR-0006", "Soybean oil, 900 ml", 799, "BRL"),
            new Product("GR-0007", "Spaghetti, 500 g", 489, "BRL"),
            new Product("GR-0008", "Tomato sauce, 340 g", 329, "BRL"),
            new Product("GR-0009", "Whole milk, 1 l", 549, "BRL"),
            new Product("GR-0010", "Butter, 200 g", 1249, "BRL"),
            new Product("GR-0011", "Rice, brown, 1 kg", 899, "BRL"),
            new Product("GR-0012", "Oat flakes, 450 g", 749, "BRL"),
            new Product("GR-0013", "Cornmeal, 1 kg", 529, "BRL"),
            new Product("GR-0014", "Salt, 1 kg", 299, "BRL"),
            new Product("GR-0015", "Eggs, dozen", 1399, "BRL"),
            new Product("GR-0016", "Cheese bread mix, 500 g", 899, "BRL"),
            new Product("GR-0017", "Guava paste, 300 g", 649, "BRL"),
            new Product("GR-0018", "Rice crackers, 150 g", 579, "BRL"),
            new Product("GR-0019", "Bananas, 1 kg", 699, "BRL"),
            new Product("GR-0020", "Lime, 1 kg", 549, "BRL"));

    private final String instance;

    SearchController(@Value("${sample.instance-name}") String instance) {
        this.instance = instance;
    }

    @GetMapping("/api/search")
    SearchResponse search(@RequestParam(defaultValue = "") String q) {
        String needle = q.trim().toLowerCase(Locale.ROOT);
        List<Product> results = CATALOG.stream()
                .filter(product -> product.name().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        return new SearchResponse(instance, true, results);
    }
}
