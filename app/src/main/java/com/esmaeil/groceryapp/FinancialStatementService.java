package com.esmaeil.groceryapp;

import java.math.BigDecimal;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds currency-isolated statements from posted account totals supplied by AccountDao. */
public final class FinancialStatementService {
    private FinancialStatementService() {}

    public static List<CurrencyStatements> build(List<AccountBalanceRow> postedRows) {
        if (postedRows == null) throw new IllegalArgumentException("بيانات الأرصدة مطلوبة");
        Map<String, CurrencyStatements> reports = new LinkedHashMap<>();
        Set<String> seenAccounts = new HashSet<>();
        for (AccountBalanceRow row : postedRows) {
            if (row == null || row.accountId == null || row.accountId.trim().isEmpty()
                    || row.accountType == null || row.accountType.trim().isEmpty()) {
                throw new IllegalArgumentException("سطر الحساب غير مكتمل");
            }
            String currency = MoneyCurrency.requireSupported(row.currencyCode);
            if (!seenAccounts.add(currency + "#" + row.accountId)) {
                throw new IllegalArgumentException("الحساب مكرر في إجماليات العملة نفسها");
            }
            if (row.totalDebit < 0 || row.totalCredit < 0) {
                throw new IllegalArgumentException("إجمالي المدين والدائن لا يقبل قيمة سالبة");
            }
            CurrencyStatements report = reports.get(currency);
            if (report == null) {
                report = new CurrencyStatements(currency);
                reports.put(currency, report);
            }
            BigDecimal debit = BigDecimal.valueOf(row.totalDebit);
            BigDecimal credit = BigDecimal.valueOf(row.totalCredit);
            BigDecimal netDebit = debit.subtract(credit);
            BigDecimal debitBalance = netDebit.signum() > 0 ? netDebit : BigDecimal.ZERO;
            BigDecimal creditBalance = netDebit.signum() < 0 ? netDebit.negate() : BigDecimal.ZERO;
            report.trialDebit = report.trialDebit.add(debitBalance);
            report.trialCredit = report.trialCredit.add(creditBalance);

            String type = row.accountType.toUpperCase(java.util.Locale.ROOT);
            if ("ASSET".equals(type)) {
                report.assets = report.assets.add(netDebit);
            } else if ("LIABILITY".equals(type)) {
                report.liabilities = report.liabilities.add(credit.subtract(debit));
            } else if ("EQUITY".equals(type)) {
                report.equity = report.equity.add(credit.subtract(debit));
            } else if ("INCOME".equals(type) || "REVENUE".equals(type)) {
                report.income = report.income.add(credit.subtract(debit));
            } else if ("EXPENSE".equals(type)) {
                report.expenses = report.expenses.add(debit.subtract(credit));
            } else {
                throw new IllegalArgumentException("نوع حساب غير مدعوم في التقارير: " + row.accountType);
            }
        }
        List<CurrencyStatements> result = new ArrayList<>(reports.values());
        for (CurrencyStatements report : result) {
            report.netIncome = report.income.subtract(report.expenses);
            report.totalEquity = report.equity.add(report.netIncome);
            report.totalLiabilitiesAndEquity = report.liabilities.add(report.totalEquity);
            report.balanceDifference = report.assets.subtract(report.totalLiabilitiesAndEquity);
        }
        return result;
    }

    /**
     * Builds reports from posted journal-line snapshots for a UTC ISO-8601 half-open period.
     * The caller should obtain rows from AccountDao.getPostedAccountLinesForPeriod.
     */
    public static List<CurrencyStatements> buildForPeriod(
            List<PostedAccountLineRow> postedLines,
            String startInclusive, String endExclusive) {
        requirePeriod(startInclusive, endExclusive);
        if (postedLines == null) throw new IllegalArgumentException("حركات الفترة مطلوبة");
        Map<String, AccountBalanceRow> totals = new LinkedHashMap<>();
        for (PostedAccountLineRow line : postedLines) {
            if (line == null || line.date == null || line.accountId == null
                    || line.accountType == null || line.currencyCode == null) {
                throw new IllegalArgumentException("سطر القيد المرحل غير مكتمل");
            }
            long lineTime = parseUtcTimestamp(line.date);
            if (lineTime < parseUtcTimestamp(startInclusive)
                    || lineTime >= parseUtcTimestamp(endExclusive)) {
                throw new IllegalArgumentException("سطر القيد خارج الفترة المحددة");
            }
            String currency = MoneyCurrency.requireSupported(line.currencyCode);
            if (line.debit < 0 || line.credit < 0) {
                throw new IllegalArgumentException("قيمة سطر القيد لا تقبل السالب");
            }
            String key = currency + "#" + line.accountId;
            AccountBalanceRow total = totals.get(key);
            if (total == null) {
                total = new AccountBalanceRow();
                total.accountId = line.accountId;
                total.accountName = line.accountName;
                total.accountType = line.accountType;
                total.currencyCode = currency;
                totals.put(key, total);
            } else if (!total.accountType.equals(line.accountType)) {
                throw new IllegalArgumentException("تصنيف الحساب غير متسق داخل الفترة");
            }
            total.totalDebit = FinancialMath.add(total.totalDebit, line.debit);
            total.totalCredit = FinancialMath.add(total.totalCredit, line.credit);
        }
        return build(new ArrayList<>(totals.values()));
    }

    /** Converts statement totals into simple immutable rows suitable for UI list binding. */
    public static List<UiRow> toUiRows(List<CurrencyStatements> reports) {
        if (reports == null) throw new IllegalArgumentException("التقارير مطلوبة");
        List<UiRow> rows = new ArrayList<>();
        for (CurrencyStatements report : reports) {
            if (report == null) throw new IllegalArgumentException("بيانات التقرير غير مكتملة");
            String currency = MoneyCurrency.requireSupported(report.currencyCode);
            rows.add(new UiRow(currency, "إجمالي ميزان المراجعة — مدين", report.trialDebit));
            rows.add(new UiRow(currency, "إجمالي ميزان المراجعة — دائن", report.trialCredit));
            rows.add(new UiRow(currency, "الإيرادات", report.income));
            rows.add(new UiRow(currency, "المصروفات", report.expenses));
            rows.add(new UiRow(currency, "صافي نتيجة الفترة", report.netIncome));
            rows.add(new UiRow(currency, "الأصول", report.assets));
            rows.add(new UiRow(currency, "الالتزامات", report.liabilities));
            rows.add(new UiRow(currency, "حقوق الملكية", report.equity));
            rows.add(new UiRow(currency, "إجمالي الالتزامات وحقوق الملكية",
                    report.totalLiabilitiesAndEquity));
        }
        return rows;
    }

    private static void requirePeriod(String startInclusive, String endExclusive) {
        if (startInclusive == null || endExclusive == null
                || parseUtcTimestamp(startInclusive) >= parseUtcTimestamp(endExclusive)) {
            throw new IllegalArgumentException("الفترة يجب أن تكون UTC ISO-8601 وبنهاية لاحقة للبداية");
        }
    }

    private static long parseUtcTimestamp(String value) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,3})?Z")) {
            throw new IllegalArgumentException("تاريخ التقرير يجب أن يكون UTC ISO-8601 صالحًا");
        }
        String normalized = value;
        int fractionStart = value.indexOf('.', 19);
        if (fractionStart < 0) {
            normalized = value.substring(0, value.length() - 1) + ".000Z";
        } else {
            String fraction = value.substring(fractionStart + 1, value.length() - 1);
            StringBuilder padded = new StringBuilder(fraction);
            while (padded.length() < 3) padded.append('0');
            normalized = value.substring(0, fractionStart) + "." + padded + "Z";
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        format.setLenient(false);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        java.util.Date parsed = format.parse(normalized, position);
        if (parsed == null || position.getIndex() != normalized.length()) {
            throw new IllegalArgumentException("تاريخ التقرير يجب أن يكون UTC ISO-8601 صالحًا");
        }
        return parsed.getTime();
    }

    public static final class UiRow {
        public final String currencyCode;
        public final String label;
        public final BigDecimal amount;

        private UiRow(String currencyCode, String label, BigDecimal amount) {
            this.currencyCode = currencyCode;
            this.label = label;
            this.amount = amount;
        }
    }

    public static final class CurrencyStatements {
        public final String currencyCode;
        public BigDecimal trialDebit = BigDecimal.ZERO;
        public BigDecimal trialCredit = BigDecimal.ZERO;
        public BigDecimal income = BigDecimal.ZERO;
        public BigDecimal expenses = BigDecimal.ZERO;
        public BigDecimal netIncome = BigDecimal.ZERO;
        public BigDecimal assets = BigDecimal.ZERO;
        public BigDecimal liabilities = BigDecimal.ZERO;
        public BigDecimal equity = BigDecimal.ZERO;
        public BigDecimal totalEquity = BigDecimal.ZERO;
        public BigDecimal totalLiabilitiesAndEquity = BigDecimal.ZERO;
        public BigDecimal balanceDifference = BigDecimal.ZERO;

        private CurrencyStatements(String currencyCode) {
            this.currencyCode = currencyCode;
        }

        public boolean trialBalanceMatches() {
            return trialDebit.compareTo(trialCredit) == 0;
        }

        public boolean balanceSheetMatches() {
            return balanceDifference.signum() == 0;
        }
    }
}
