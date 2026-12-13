package com.esmaeil.groceryapp;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;

/** Immutable effective-dated SAR/YER rates and per-invoice historical snapshots. */
public final class ExchangeRateService {
    private static final String RATE_PREFIX = "fx_rate:SAR:YER:";
    private static final String SNAPSHOT_PREFIX = "fx_snapshot:invoice:";
    private final AppDatabase database;

    public ExchangeRateService(AppDatabase database) {
        this.database = database;
    }

    public void setSarToYerRate(BigDecimal sarToYer, long effectiveAt, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
        if (sarToYer == null || sarToYer.signum() <= 0 || effectiveAt <= 0
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("سعر الصرف وتاريخه وسبب التحديث مطلوبة");
        }
        long scaled = QuantityMath.toScaled(sarToYer);
        String key = RATE_PREFIX + String.format(java.util.Locale.ROOT, "%020d", effectiveAt);
        database.runInTransaction(() -> {
            if (database.erpDao().getSetting(key) != null) {
                throw new IllegalStateException("يوجد سعر صرف مسجل مسبقاً لهذا التاريخ؛ لا تُعدّل التاريخ التاريخي");
            }
            database.erpDao().putSetting(key, Long.toString(scaled));
            AccountingAccounts.audit(database, actor.userId, "CREATE", "EXCHANGE_RATE",
                    key, "1 SAR = " + sarToYer.toPlainString() + " YER؛ " + reason.trim(),
                    System.currentTimeMillis());
        });
    }

    public RateSnapshot rateAt(String currencyCode, long timestamp) {
        MoneyCurrency.requireSupported(currencyCode);
        if (MoneyCurrency.YER.equals(currencyCode)) {
            return new RateSnapshot(MoneyCurrency.YER, QuantityMath.SCALE, timestamp);
        }
        List<AppSetting> rates = database.erpDao().getSettingsByPrefix(RATE_PREFIX);
        long bestTime = -1;
        long bestRate = 0;
        for (AppSetting setting : rates) {
            String suffix = setting.settingKey.substring(RATE_PREFIX.length());
            long effectiveAt;
            long rate;
            try {
                effectiveAt = Long.parseLong(suffix);
                rate = Long.parseLong(setting.settingValue);
            } catch (NumberFormatException invalid) {
                throw new IllegalStateException("سجل سعر صرف تالف: " + setting.settingKey, invalid);
            }
            if (effectiveAt <= timestamp && effectiveAt > bestTime && rate > 0) {
                bestTime = effectiveAt;
                bestRate = rate;
            }
        }
        return bestTime < 0 ? null : new RateSnapshot(MoneyCurrency.SAR, bestRate, bestTime);
    }

    public void snapshotInvoice(String invoiceId, String currencyCode, long issuedAt) {
        if (invoiceId == null || invoiceId.trim().isEmpty()) {
            throw new IllegalArgumentException("معرف الفاتورة مطلوب");
        }
        RateSnapshot rate = rateAt(currencyCode, issuedAt);
        if (rate == null) {
            throw new IllegalStateException("لا يوجد سعر صرف SAR/YER ساري بتاريخ الفاتورة؛ سجّل السعر أولاً");
        }
        putSnapshot(invoiceId, rate);
    }

    public void copyInvoiceSnapshot(String originalInvoiceId, String newInvoiceId,
                                    String currencyCode, long issuedAt) {
        String original = database.erpDao().getSetting(SNAPSHOT_PREFIX + originalInvoiceId);
        if (original != null) {
            database.erpDao().putSetting(SNAPSHOT_PREFIX + newInvoiceId, original);
        } else if (MoneyCurrency.YER.equals(currencyCode)) {
            putSnapshot(newInvoiceId, new RateSnapshot(MoneyCurrency.YER,
                    QuantityMath.SCALE, issuedAt));
        } else {
            // Historical SAR documents created before rate snapshots are never revalued.
            database.erpDao().putSetting(SNAPSHOT_PREFIX + newInvoiceId,
                    "SAR|0|0|LEGACY_RATE_NOT_RECORDED");
        }
    }

    public RateSnapshot invoiceSnapshot(String invoiceId) {
        String value = database.erpDao().getSetting(SNAPSHOT_PREFIX + invoiceId);
        if (value == null) return null;
        String[] parts = value.split("\\|", -1);
        if (parts.length < 3) throw new IllegalStateException("لقطة سعر الصرف تالفة للفاتورة " + invoiceId);
        try {
            return new RateSnapshot(parts[0], Long.parseLong(parts[1]), Long.parseLong(parts[2]));
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("لقطة سعر الصرف تالفة للفاتورة " + invoiceId, invalid);
        }
    }

    public long convert(long amount, String fromCurrency, String toCurrency, long timestamp) {
        MoneyCurrency.requireSupported(fromCurrency);
        MoneyCurrency.requireSupported(toCurrency);
        if (amount < 0) throw new IllegalArgumentException("المبلغ لا يمكن أن يكون سالباً");
        if (fromCurrency.equals(toCurrency)) return amount;
        RateSnapshot rate = rateAt(MoneyCurrency.SAR.equals(fromCurrency)
                || MoneyCurrency.SAR.equals(toCurrency) ? MoneyCurrency.SAR : MoneyCurrency.YER,
                timestamp);
        if (rate == null || rate.rateScaled <= 0) {
            throw new IllegalStateException("لا يوجد سعر صرف تاريخي ساري للتاريخ المحدد");
        }
        BigInteger numerator = MoneyCurrency.SAR.equals(fromCurrency)
                ? BigInteger.valueOf(amount).multiply(BigInteger.valueOf(rate.rateScaled))
                : BigInteger.valueOf(amount).multiply(BigInteger.valueOf(QuantityMath.SCALE));
        BigInteger denominator = MoneyCurrency.SAR.equals(fromCurrency)
                ? BigInteger.valueOf(QuantityMath.SCALE)
                : BigInteger.valueOf(rate.rateScaled);
        BigInteger[] qr = numerator.divideAndRemainder(denominator);
        if (qr[1].shiftLeft(1).compareTo(denominator) >= 0) qr[0] = qr[0].add(BigInteger.ONE);
        return FinancialMath.exactLong(qr[0]);
    }

    private void putSnapshot(String invoiceId, RateSnapshot rate) {
        database.erpDao().putSetting(SNAPSHOT_PREFIX + invoiceId,
                rate.currencyCode + "|" + rate.rateScaled + "|" + rate.effectiveAt);
    }

    public static final class RateSnapshot {
        public final String currencyCode;
        public final long rateScaled;
        public final long effectiveAt;
        private RateSnapshot(String currencyCode, long rateScaled, long effectiveAt) {
            this.currencyCode = currencyCode;
            this.rateScaled = rateScaled;
            this.effectiveAt = effectiveAt;
        }
    }
}
