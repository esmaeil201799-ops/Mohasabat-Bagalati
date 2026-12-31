package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class FinancialStatementServiceTest {
    @Test
    public void buildsBalancedTrialIncomeAndPositionStatementsPerCurrency() {
        List<AccountBalanceRow> rows = Arrays.asList(
                row("cash", "ASSET", "YER", 1_000, 0),
                row("payable", "LIABILITY", "YER", 0, 200),
                row("capital", "EQUITY", "YER", 0, 300),
                row("sales", "REVENUE", "YER", 0, 800),
                row("expense", "EXPENSE", "YER", 300, 0),
                row("cash-sar", "ASSET", "SAR", 50, 0),
                row("capital-sar", "EQUITY", "SAR", 0, 50));

        List<FinancialStatementService.CurrencyStatements> reports =
                FinancialStatementService.build(rows);
        assertEquals(2, reports.size());

        FinancialStatementService.CurrencyStatements yer = reports.get(0);
        assertEquals("YER", yer.currencyCode);
        assertTrue(yer.trialBalanceMatches());
        assertTrue(yer.balanceSheetMatches());
        assertEquals(new BigDecimal("500"), yer.netIncome);
        assertEquals(new BigDecimal("1000"), yer.assets);
        assertEquals(new BigDecimal("1000"), yer.totalLiabilitiesAndEquity);

        FinancialStatementService.CurrencyStatements sar = reports.get(1);
        assertEquals("SAR", sar.currencyCode);
        assertTrue(sar.trialBalanceMatches());
        assertTrue(sar.balanceSheetMatches());
        assertEquals(BigDecimal.ZERO, sar.income);
    }

    @Test
    public void buildsPeriodStatementsFromPostedLinesAndCreatesUiRows() {
        List<PostedAccountLineRow> lines = Arrays.asList(
                line("cash", "Cash", "ASSET", "YER", 1_000, 0),
                line("capital", "Capital", "EQUITY", "YER", 0, 300),
                line("sales", "Sales", "REVENUE", "YER", 0, 800),
                line("expense", "Expense", "EXPENSE", "YER", 100, 0));

        List<FinancialStatementService.CurrencyStatements> reports =
                FinancialStatementService.buildForPeriod(lines,
                        "2026-12-01T00:00:00.000Z", "2027-01-01T00:00:00.000Z");
        assertEquals(1, reports.size());
        assertEquals(new BigDecimal("700"), reports.get(0).netIncome);
        assertTrue(reports.get(0).trialBalanceMatches());
        assertTrue(reports.get(0).balanceSheetMatches());

        List<FinancialStatementService.UiRow> uiRows =
                FinancialStatementService.toUiRows(reports);
        assertEquals(9, uiRows.size());
        assertEquals("YER", uiRows.get(0).currencyCode);
        assertEquals("صافي نتيجة الفترة", uiRows.get(4).label);
        assertEquals(new BigDecimal("700"), uiRows.get(4).amount);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsPeriodLineOutsideRequestedRange() {
        PostedAccountLineRow outside = line(
                "cash", "Cash", "ASSET", "YER", 10, 0);
        outside.date = "2026-11-30T23:59:59.999Z";
        FinancialStatementService.buildForPeriod(Arrays.asList(outside),
                "2026-12-01T00:00:00.000Z", "2027-01-01T00:00:00.000Z");
    }

    @Test
    public void keepsYerAndSarStatementsSeparateAndRejectsDuplicateAccountRows() {
        List<FinancialStatementService.CurrencyStatements> reports =
                FinancialStatementService.build(Arrays.asList(
                        row("cash", "ASSET", "YER", 700, 0),
                        row("capital", "EQUITY", "YER", 0, 700),
                        row("cash-SAR", "ASSET", "SAR", 35, 0),
                        row("capital-SAR", "EQUITY", "SAR", 0, 35)));
        assertEquals(2, reports.size());
        assertEquals("YER", reports.get(0).currencyCode);
        assertEquals("SAR", reports.get(1).currencyCode);
        assertEquals(new BigDecimal("700"), reports.get(0).assets);
        assertEquals(new BigDecimal("35"), reports.get(1).assets);

        try {
            FinancialStatementService.build(Arrays.asList(
                    row("cash", "ASSET", "YER", 1, 0),
                    row("cash", "ASSET", "YER", 2, 0)));
            org.junit.Assert.fail("duplicate account aggregate accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("مكرر"));
        }
    }

    @Test
    public void validatesRealUtcDatesAndUsesHalfOpenFractionalBoundaries() {
        PostedAccountLineRow atStart = line("cash", "Cash", "ASSET", "YER", 10, 0);
        atStart.date = "2026-12-01T00:00:00Z";
        PostedAccountLineRow atEnd = line("cash", "Cash", "ASSET", "YER", 20, 0);
        atEnd.date = "2027-01-01T00:00:00.000Z";
        List<FinancialStatementService.CurrencyStatements> reports =
                FinancialStatementService.buildForPeriod(Arrays.asList(atStart),
                        "2026-12-01T00:00:00.000Z", "2027-01-01T00:00:00Z");
        assertEquals(new BigDecimal("10"), reports.get(0).assets);
        try {
            FinancialStatementService.buildForPeriod(Arrays.asList(atEnd),
                    "2026-12-01T00:00:00Z", "2027-01-01T00:00:00Z");
            org.junit.Assert.fail("exclusive end boundary included");
        } catch (IllegalArgumentException expected) {
            // Half-open period excludes the exact end.
        }
        try {
            FinancialStatementService.buildForPeriod(Arrays.asList(atStart),
                    "2026-02-30T00:00:00Z", "2027-01-01T00:00:00Z");
            org.junit.Assert.fail("invalid calendar date accepted");
        } catch (IllegalArgumentException expected) {
            // Strict UTC calendar validation.
        }
    }

    @Test
    public void rejectsOverflowWhenAggregatingPostedLines() {
        PostedAccountLineRow first = line("cash", "Cash", "ASSET", "YER", Long.MAX_VALUE, 0);
        PostedAccountLineRow second = line("cash", "Cash", "ASSET", "YER", 1, 0);
        try {
            FinancialStatementService.buildForPeriod(Arrays.asList(first, second),
                    "2026-12-01T00:00:00Z", "2027-01-01T00:00:00Z");
            org.junit.Assert.fail("overflow wrapped during report aggregation");
        } catch (ArithmeticException expected) {
            // Exact financial aggregation must not wrap.
        }
    }

    private static PostedAccountLineRow line(String accountId, String accountName,
                                             String type, String currency,
                                             long debit, long credit) {
        PostedAccountLineRow line = new PostedAccountLineRow();
        line.entryId = "entry";
        line.date = "2026-12-15T12:00:00.000Z";
        line.accountId = accountId;
        line.accountName = accountName;
        line.accountType = type;
        line.currencyCode = currency;
        line.debit = debit;
        line.credit = credit;
        return line;
    }

    private static AccountBalanceRow row(String id, String type, String currency,
                                         long debit, long credit) {
        AccountBalanceRow row = new AccountBalanceRow();
        row.accountId = id;
        row.accountType = type;
        row.currencyCode = currency;
        row.totalDebit = debit;
        row.totalCredit = credit;
        return row;
    }
}
