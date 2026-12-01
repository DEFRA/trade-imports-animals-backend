package uk.gov.defra.trade.imports.animals.outbox.gbnag;

import java.util.List;

public record LineTradeDelivery(ProductUnitQuantity productUnitQuantity) {

    public record ProductUnitQuantity(Long content, String unitCode) {}

    @SuppressWarnings("java:S1168")
    static List<LineTradeDelivery> ofQuantity(Long quantity) {
        if (quantity == null) {
            return null;
        }
        return List.of(new LineTradeDelivery(new ProductUnitQuantity(quantity, null)));
    }
}
