package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PartnerAgingServiceTest {
    @Test public void classifiesInvoiceAgesIntoFourBuckets() {
        assertEquals(0, PartnerAgingService.bucketIndex(0));
        assertEquals(0, PartnerAgingService.bucketIndex(30));
        assertEquals(1, PartnerAgingService.bucketIndex(31));
        assertEquals(1, PartnerAgingService.bucketIndex(60));
        assertEquals(2, PartnerAgingService.bucketIndex(61));
        assertEquals(2, PartnerAgingService.bucketIndex(90));
        assertEquals(3, PartnerAgingService.bucketIndex(91));
    }

    @Test public void futureInvoicesHaveZeroAge() {
        assertEquals(0L, PartnerAgingService.ageDays(200, 100));
    }

    @Test public void outstandingSubtractsPaymentsAndReturns() {
        Invoice invoice = new Invoice();
        invoice.status = "POSTED";
        invoice.total = 1000;
        invoice.paid = 300;
        invoice.returnedAmount = 200;
        assertEquals(500L, PartnerAgingService.outstandingAmount(invoice));
    }

    @Test public void unpostedOrFullySettledInvoicesDoNotContribute() {
        Invoice invoice = new Invoice();
        invoice.status = "DRAFT";
        invoice.total = 1000;
        assertEquals(0L, PartnerAgingService.outstandingAmount(invoice));
        invoice.status = "POSTED";
        invoice.paid = 1000;
        assertEquals(0L, PartnerAgingService.outstandingAmount(invoice));
    }
}
