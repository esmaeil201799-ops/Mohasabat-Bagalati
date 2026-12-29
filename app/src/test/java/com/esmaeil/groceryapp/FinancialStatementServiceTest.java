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
