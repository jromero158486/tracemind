package dev.tracemind.catalog;

public record Product(String sku, String name, long priceCents, int stock, long unitsSold30d) {
}
