package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class InvoiceNumberServiceTest {
    @Test public void assignsStablePrefixesForSupportedDocuments() {
        assertEquals("SAL", InvoiceNumberService.prefixFor("SALE_CASH"));
        assertEquals("SAL", InvoiceNumberService.prefixFor("SALE_CREDIT"));
        assertEquals("PUR", InvoiceNumberService.prefixFor("PURCHASE"));
        assertEquals("SRT", InvoiceNumberService.prefixFor("SALE_RETURN"));
        assertEquals("PRT", InvoiceNumberService.prefixFor("PURCHASE_RETURN"));
    }

    @Test public void rejectsUnknownDocumentTypes() {
        try {
            InvoiceNumberService.prefixFor("UNKNOWN");
            fail("unknown document type accepted");
        } catch (IllegalArgumentException expected) { }
    }
}
