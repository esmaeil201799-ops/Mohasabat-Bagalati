package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class PartnerBalanceServiceTest {
    @Test
    public void customerAndSupplierMovementsUseOppositeNaturalDirections() {
        assertEquals(125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 125L, 0L));
        assertEquals(-125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 0L, 125L));
        assertEquals(125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_SUPPLIER, 0L, 125L));
        assertEquals(-125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_SUPPLIER, 125L, 0L));
    }

    @Test
    public void labelsDistinguishAmountsOwedByAndOwedToEachPartnerType() {
        assertEquals("عليه (مدين)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, 10L));
        assertEquals("له (دائن)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, -10L));
        assertEquals("له (دائن)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_SUPPLIER, 10L));
        assertEquals("عليه (مدين)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_SUPPLIER, -10L));
        assertEquals("متزن", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, 0L));
    }

    @Test
    public void partnerMovementRejectsInvalidLines() {
        expectIllegalArgument(() -> PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, -1L, 0L));
        expectIllegalArgument(() -> PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 1L, 1L));
    }

    @Test
    public void snapshotUsesBalancesBeforeAndAfterAllLinesInTargetEntry() {
        java.util.List<PartnerStatementRow> rows = new java.util.ArrayList<>();
        rows.add(row("entry-1", MoneyCurrency.YER, 100, 0));
        rows.add(row("entry-1", MoneyCurrency.SAR, 20, 0));
        rows.add(row("entry-2", MoneyCurrency.YER, 0, 30));
        rows.add(row("entry-2", MoneyCurrency.YER, 0, 10));
        rows.add(row("entry-3", MoneyCurrency.SAR, 0, 5));

        PartnerBalanceSnapshot snapshot = PartnerBalanceService.calculateSnapshot(
                BusinessPartner.TYPE_CUSTOMER, rows, "entry-2");

        assertEquals(Long.valueOf(100L), snapshot.previous.get(MoneyCurrency.YER));
        assertEquals(Long.valueOf(20L), snapshot.previous.get(MoneyCurrency.SAR));
        assertEquals(Long.valueOf(60L), snapshot.current.get(MoneyCurrency.YER));
        assertEquals(Long.valueOf(20L), snapshot.current.get(MoneyCurrency.SAR));
    }

    @Test
    public void supplierSnapshotReversesNaturalDirectionAndKeepsOtherCurrencySeparate() {
        java.util.List<PartnerStatementRow> rows = new java.util.ArrayList<>();
        rows.add(row("before", MoneyCurrency.YER, 0, 500));
        rows.add(row("target", MoneyCurrency.YER, 120, 0));
        rows.add(row("target", MoneyCurrency.SAR, 0, 7));

        PartnerBalanceSnapshot snapshot = PartnerBalanceService.calculateSnapshot(
                BusinessPartner.TYPE_SUPPLIER, rows, "target");

        assertEquals(Long.valueOf(500L), snapshot.previous.get(MoneyCurrency.YER));
        assertEquals(Long.valueOf(380L), snapshot.current.get(MoneyCurrency.YER));
        assertEquals(Long.valueOf(7L), snapshot.current.get(MoneyCurrency.SAR));
    }

    @Test
    public void cashSaleWithoutPartnerLedgerLineKeepsBalanceUnchangedAtItsPostingTime() {
        java.util.List<PartnerStatementRow> rows = new java.util.ArrayList<>();
        PartnerStatementRow before = row("before", MoneyCurrency.YER, 700, 0);
        before.date = "2026-01-01T09:00:00Z";
        PartnerStatementRow after = row("after", MoneyCurrency.YER, 0, 200);
        after.date = "2026-01-01T11:00:00Z";
        rows.add(before);
        rows.add(after);

        PartnerBalanceSnapshot snapshot = PartnerBalanceService.calculateSnapshot(
                BusinessPartner.TYPE_CUSTOMER, rows, "cash-sale", "2026-01-01T10:00:00Z");

        assertEquals(Long.valueOf(700L), snapshot.previous.get(MoneyCurrency.YER));
        assertEquals(Long.valueOf(700L), snapshot.current.get(MoneyCurrency.YER));
    }

    @Test
    public void snapshotRejectsAnEntryNotPresentWhenItsPostingDateIsUnknown() {
        java.util.List<PartnerStatementRow> rows = new java.util.ArrayList<>();
        rows.add(row("other", MoneyCurrency.YER, 10, 0));
        expectIllegalState(() -> PartnerBalanceService.calculateSnapshot(
                BusinessPartner.TYPE_CUSTOMER, rows, "missing"));
    }

    private static PartnerStatementRow row(String entryId, String currency,
                                            long debit, long credit) {
        PartnerStatementRow row = new PartnerStatementRow();
        row.entryId = entryId;
        row.date = "2026-01-01T00:00:00Z";
        row.currencyCode = currency;
        row.debit = debit;
        row.credit = credit;
        return row;
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            fail("missing journal entry accepted");
        } catch (IllegalStateException expected) {
            // Expected.
        }
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
            fail("invalid partner movement accepted");
        } catch (IllegalArgumentException expected) {
            // Expected validation failure.
        }
    }

}
