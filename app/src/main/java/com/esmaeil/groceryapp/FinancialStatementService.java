package com.esmaeil.groceryapp;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds currency-isolated statements from posted account totals supplied by AccountDao. */
public final class FinancialStatementService {
    private FinancialStatementService() {}

    public static List<CurrencyStatements> build(List<AccountBalanceRow> postedRows) {
        if (postedRows == null) throw new IllegalArgumentException("بيانات الأرصدة مطلوبة");
        Map<String, CurrencyStatements> reports = new LinkedHashMap<>();
        for (AccountBalanceRow row : postedRows) {
            if (row == null || row.accountId == null || row.accountType == null) {
                throw new IllegalArgumentException("سطر الحساب غير مكتمل");
            }
            String currency = MoneyCurrency.requireSupported(row.currencyCode);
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
