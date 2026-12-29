package com.esmaeil.groceryapp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Builds a read-only stock summary in every active unit without changing canonical stock. */
public final class InventoryQuantitySummaryService {
    private InventoryQuantitySummaryService() {}

    public static List<UnitTotal> summarize(InventoryItem item, String baseUnitName,
                                            List<UnitConversion> conversions,
                                            Map<String, String> unitNames) {
        if (item == null || item.quantityScaled < 0) {
            throw new IllegalArgumentException("الصنف أو رصيد المخزون غير صالح");
        }
        List<UnitTotal> totals = new ArrayList<>();
        String baseName = nonBlank(baseUnitName) ? baseUnitName : item.baseUnitId;
        if (nonBlank(item.baseUnitId) && nonBlank(baseName)) {
            totals.add(new UnitTotal(item.baseUnitId, baseName,
                    BigDecimal.valueOf(item.quantityScaled)
                            .divide(BigDecimal.valueOf(QuantityMath.SCALE), 6,
                                    RoundingMode.HALF_UP)));
        }
        if (conversions != null) {
            for (UnitConversion conversion : conversions) {
                if (conversion == null || !conversion.isActive
                        || !item.itemId.equals(conversion.itemId)
                        || !nonBlank(conversion.unitId)
                        || conversion.unitId.equals(item.baseUnitId)
                        || conversion.baseUnitsPerUnitScaled <= 0) {
                    continue;
                }
                String name = unitNames == null ? null : unitNames.get(conversion.unitId);
                if (!nonBlank(name)) {
                    continue;
                }
                BigDecimal amount = BigDecimal.valueOf(item.quantityScaled)
                        .divide(BigDecimal.valueOf(conversion.baseUnitsPerUnitScaled),
                                6, RoundingMode.HALF_UP);
                totals.add(new UnitTotal(conversion.unitId, name, amount));
            }
        }
        return Collections.unmodifiableList(totals);
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    public static final class UnitTotal {
        public final String unitId;
        public final String unitName;
        public final BigDecimal quantity;

        private UnitTotal(String unitId, String unitName, BigDecimal quantity) {
            this.unitId = unitId;
            this.unitName = unitName;
            this.quantity = quantity;
        }
    }
}
