package com.esmaeil.groceryapp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable per-currency partner balances immediately before and after one posted entry. */
public final class PartnerBalanceSnapshot {
    public final Map<String, Long> previous;
    public final Map<String, Long> current;

    PartnerBalanceSnapshot(Map<String, Long> previous, Map<String, Long> current) {
        this.previous = Collections.unmodifiableMap(new LinkedHashMap<>(previous));
        this.current = Collections.unmodifiableMap(new LinkedHashMap<>(current));
    }
}
