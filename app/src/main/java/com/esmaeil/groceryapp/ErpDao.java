package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;
import java.util.List;

@Dao
public interface ErpDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertWorkShiftIfMissing(WorkShift shift);

    @Query("SELECT * FROM work_shifts WHERE shiftId = :shiftId LIMIT 1")
    WorkShift getWorkShift(String shiftId);

    @Query("SELECT * FROM work_shifts WHERE userId = :userId AND cashBoxId = :cashBoxId "
            + "AND status = 'OPEN' ORDER BY openedAt DESC LIMIT 1")
    WorkShift getOpenWorkShift(String userId, String cashBoxId);

    @Query("SELECT COUNT(*) FROM work_shifts WHERE userId = :userId AND cashBoxId = :cashBoxId "
            + "AND status = 'OPEN'")
    int countOpenWorkShifts(String userId, String cashBoxId);

    @Query("UPDATE work_shifts SET closedAt = :closedAt, expectedCash = :expectedCash, "
            + "actualCash = :actualCash, status = 'CLOSED' "
            + "WHERE shiftId = :shiftId AND status = 'OPEN'")
    int closeWorkShiftIfOpen(String shiftId, long closedAt, long expectedCash, long actualCash);

    @Query("SELECT * FROM cash_movements WHERE shiftId = :shiftId ORDER BY createdAt, movementId")
    List<CashMovement> getCashMovementsForShift(String shiftId);

    @Query("SELECT * FROM journal_entries WHERE shiftId = :shiftId AND isPosted = 1 "
            + "ORDER BY date, entryId")
    List<JournalEntry> getPostedJournalEntriesForShift(String shiftId);

    @Query("SELECT referenceType, COALESCE(SUM(amount), 0) AS total "
            + "FROM cash_movements WHERE shiftId = :shiftId GROUP BY referenceType "
            + "ORDER BY referenceType")
    List<ShiftReferenceTotal> getShiftCashTotalsByReferenceType(String shiftId);

    @Query("SELECT COALESCE(SUM(amount), 0) FROM cash_movements "
            + "WHERE shiftId = :shiftId AND referenceType = :referenceType")
    long getShiftCashMovementTotal(String shiftId, String referenceType);

    @Query("SELECT COALESCE(SUM(amount), 0) FROM cash_movements WHERE shiftId = :shiftId")
    long getShiftCashMovementBalance(String shiftId);

    @Query("SELECT * FROM cash_movements WHERE movementId = :movementId LIMIT 1")
    CashMovement getCashMovementByIdempotencyKey(String movementId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertCashMovementIfMissing(CashMovement movement);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertPartner(BusinessPartner partner);

    @Update
    int updatePartner(BusinessPartner partner);

    @Query("SELECT * FROM business_partners WHERE type = 'CUSTOMER' AND isActive = 1 "
            + "ORDER BY name COLLATE NOCASE")
    List<BusinessPartner> getActiveCustomers();

    @Query("SELECT * FROM business_partners WHERE type = 'CUSTOMER' AND isActive = 1 "
            + "ORDER BY name COLLATE NOCASE")
    List<BusinessPartner> getCustomers();

    @Query("SELECT * FROM business_partners WHERE type = 'SUPPLIER' AND isActive = 1 "
            + "ORDER BY name COLLATE NOCASE")
    List<BusinessPartner> getSuppliers();

    @Query("SELECT * FROM business_partners WHERE isActive = 0 ORDER BY type, name COLLATE NOCASE")
    List<BusinessPartner> getArchivedPartners();

    @Query("SELECT * FROM business_partners WHERE type = 'SUPPLIER' AND isActive = 1 "
            + "AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE")
    List<BusinessPartner> searchSuppliers(String query);

    @Query("SELECT * FROM business_partners WHERE type = 'CUSTOMER' AND isActive = 1 "
            + "AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE")
    List<BusinessPartner> searchCustomers(String query);

    @Query("SELECT * FROM business_partners WHERE type = :type AND isActive = 1 "
            + "AND name = :name COLLATE NOCASE LIMIT 1")
    BusinessPartner getActivePartnerByName(String type, String name);

    @Query("UPDATE business_partners SET isActive = 0 "
            + "WHERE partnerId = :partnerId AND isActive = 1")
    int softDeletePartner(String partnerId);

    @Query("SELECT CASE WHEN a.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END "
            + "FROM journal_lines jl INNER JOIN journal_entries je ON je.entryId = jl.entryId "
            + "INNER JOIN accounts a ON a.accountId = jl.accountId "
            + "WHERE jl.partnerId = :partnerId AND je.isPosted = 1 "
            + "GROUP BY CASE WHEN a.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END "
            + "HAVING SUM(jl.debit - jl.credit) != 0")
    List<String> getPartnerCurrenciesWithNonZeroPostedBalance(String partnerId);

    @Query("SELECT COUNT(*) FROM invoices WHERE partnerId = :partnerId "
            + "AND status = 'POSTED' AND total > paid + returnedAmount")
    int countOpenPostedPartnerInvoices(String partnerId);

    /** Posted customer credit invoices still carrying an unpaid receivable. */
    @Query("SELECT COUNT(*) FROM invoices WHERE status = 'POSTED' "
            + "AND type = 'SALE_CREDIT' AND total > paid + returnedAmount")
    int countOutstandingPostedCreditSales();

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertCashBox(CashBox cashBox);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertCashBoxIfMissing(CashBox cashBox);

    @Query("SELECT * FROM cash_boxes WHERE cashBoxId = :cashBoxId LIMIT 1")
    CashBox getCashBox(String cashBoxId);

    @Query("SELECT * FROM cash_boxes WHERE currencyCode = :currencyCode "
            + "AND isActive = 1 ORDER BY createdAt LIMIT 1")
    CashBox getActiveCashBoxForCurrency(String currencyCode);

    @Query("SELECT * FROM cash_boxes WHERE isActive = 1 ORDER BY createdAt LIMIT 1")
    CashBox getFirstActiveCashBox();

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertInvoice(Invoice invoice);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertInvoiceLines(List<InvoiceLine> lines);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertPayment(Payment payment);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertCashMovement(CashMovement movement);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertExpense(Expense expense);

    @Query("SELECT * FROM expenses WHERE idempotencyKey = :key LIMIT 1")
    Expense getExpenseByIdempotencyKey(String key);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertOwnerWithdrawal(OwnerWithdrawal withdrawal);

    @Query("SELECT * FROM owner_withdrawals WHERE idempotencyKey = :key LIMIT 1")
    OwnerWithdrawal getOwnerWithdrawalByIdempotencyKey(String key);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertAuditEvent(AuditEvent event);

    @Query("SELECT COUNT(*) FROM audit_events WHERE entityType = :entityType AND entityId = :entityId")
    int countAuditEventsForEntity(String entityType, String entityId);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertAppSetting(AppSetting setting);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertUnitConversion(UnitConversion conversion);

    @Query("SELECT * FROM business_partners WHERE partnerId = :partnerId LIMIT 1")
    BusinessPartner getPartner(String partnerId);

    @Query("SELECT je.entryId AS entryId, je.date AS date, je.description AS description, "
            + "je.referenceType AS referenceType, je.referenceId AS referenceId, "
            + "jl.accountId AS accountId, "
            + "CASE WHEN jl.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END AS currencyCode, "
            + "jl.debit AS debit, jl.credit AS credit "
            + "FROM journal_lines jl INNER JOIN journal_entries je ON je.entryId = jl.entryId "
            + "WHERE jl.partnerId = :partnerId AND je.isPosted = 1 "
            + "ORDER BY je.date ASC, je.entryId ASC")
    List<PartnerStatementRow> getPartnerStatementRows(String partnerId);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertAppUser(AppUser user);

    @Update
    int updateAppUser(AppUser user);

    @Query("SELECT * FROM app_users WHERE username = :username COLLATE NOCASE LIMIT 1")
    AppUser getAppUserByUsername(String username);

    @Query("SELECT * FROM app_users WHERE userId = :userId LIMIT 1")
    AppUser getAppUser(String userId);

    @Query("SELECT COUNT(*) FROM app_users")
    int countAppUsers();

    @Query("SELECT * FROM app_users WHERE isActive = 1 ORDER BY createdAt")
    List<AppUser> getActiveAppUsers();

    /** Read-only candidates for the posting-correction review screen. */
    @Query("SELECT i.invoiceId AS invoiceId, COALESCE(n.settingValue, i.invoiceId) AS documentNumber, "
            + "i.type AS documentType, i.partnerId AS partnerId, COALESCE(p.name, '—') AS partnerName, "
            + "i.currencyCode AS currencyCode, i.total AS total, i.paid AS paid, "
            + "i.returnedAmount AS returnedAmount, i.status AS status, i.issuedAt AS issuedAt, "
            + "i.journalEntryId AS journalEntryId "
            + "FROM invoices i LEFT JOIN business_partners p ON p.partnerId = i.partnerId "
            + "LEFT JOIN app_settings n ON n.settingKey = 'invoice_number:' || i.invoiceId "
            + "WHERE (:query = '' OR i.invoiceId LIKE '%' || :query || '%' "
            + "OR n.settingValue LIKE '%' || :query || '%' "
            + "OR i.partnerId LIKE '%' || :query || '%' "
            + "OR p.name LIKE '%' || :query || '%') "
            + "ORDER BY i.issuedAt DESC, i.invoiceId DESC LIMIT 100")
    List<PostingCorrectionCandidate> searchPostingCorrectionCandidates(String query);

    @Query("SELECT * FROM invoices WHERE idempotencyKey = :key LIMIT 1")
    Invoice getInvoiceByIdempotencyKey(String key);

    @Query("SELECT * FROM invoices WHERE invoiceId = :invoiceId LIMIT 1")
    Invoice getInvoice(String invoiceId);

    @Update
    int updateInvoice(Invoice invoice);

    @Query("SELECT * FROM invoices WHERE status = 'POSTED' "
            + "AND type IN ('SALE_CASH', 'SALE_CREDIT') "
            + "ORDER BY issuedAt DESC LIMIT 100")
    List<Invoice> getRecentSales();

    @Query("SELECT * FROM invoices WHERE status = 'POSTED' AND type = :type "
            + "ORDER BY issuedAt DESC LIMIT 100")
    List<Invoice> getRecentInvoicesByType(String type);

    @Query("SELECT * FROM invoices WHERE status = 'POSTED' AND type IN (:types) "
            + "ORDER BY issuedAt DESC LIMIT 100")
    List<Invoice> getRecentInvoicesByTypes(List<String> types);

    @Query("SELECT * FROM invoices WHERE status = 'POSTED' AND type IN (:types) "
            + "AND total > paid + returnedAmount ORDER BY issuedAt DESC")
    List<Invoice> getOutstandingInvoicesByTypes(List<String> types);

    @Query("SELECT i.* FROM invoices i LEFT JOIN business_partners p "
            + "ON p.partnerId = i.partnerId WHERE i.status = 'POSTED' AND "
            + "(i.type IN ('SALE_CASH', 'SALE_CREDIT') OR i.type = 'SALE_RETURN') "
            + "AND (i.invoiceId LIKE '%' || :query || '%' OR p.name LIKE '%' || :query || '%') "
            + "ORDER BY i.issuedAt DESC LIMIT 100")
    List<Invoice> searchSales(String query);

    @Query("SELECT COALESCE(SUM(CASE WHEN type = 'SALE_RETURN' THEN -total ELSE total END), 0) "
            + "FROM invoices WHERE status = 'POSTED' "
            + "AND type IN ('SALE_CASH', 'SALE_CREDIT', 'SALE_RETURN') "
            + "AND issuedAt >= :start AND issuedAt < :end AND currencyCode = :currencyCode")
    long getSalesTotal(long start, long end, String currencyCode);

    @Query("SELECT COALESCE(SUM(CASE WHEN type = 'PURCHASE_RETURN' THEN -total ELSE total END), 0) "
            + "FROM invoices WHERE status = 'POSTED' "
            + "AND type IN ('PURCHASE', 'PURCHASE_RETURN') "
            + "AND issuedAt >= :start AND issuedAt < :end AND currencyCode = :currencyCode")
    long getPurchasesTotal(long start, long end, String currencyCode);

    @Query("SELECT COALESCE(SUM(CASE WHEN p.type = 'CUSTOMER' THEN jl.debit - jl.credit "
            + "ELSE jl.credit - jl.debit END), 0) "
            + "FROM journal_lines jl INNER JOIN journal_entries je ON je.entryId = jl.entryId "
            + "INNER JOIN business_partners p ON p.partnerId = jl.partnerId "
            + "INNER JOIN accounts a ON a.accountId = jl.accountId "
            + "WHERE je.isPosted = 1 AND p.type = :partnerType "
            + "AND CASE WHEN a.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END = :currencyCode")
    long getPostedPartnerNetBalance(String partnerType, String currencyCode);

    @Query("SELECT COALESCE(SUM(amount), 0) FROM cash_movements WHERE cashBoxId = :cashBoxId")
    long getCashBoxBalance(String cashBoxId);

    @Query("SELECT COALESCE(SUM(m.amount), 0) FROM cash_movements m "
            + "JOIN cash_boxes b ON b.cashBoxId = m.cashBoxId "
            + "WHERE b.currencyCode = :currencyCode")
    long getCashBalance(String currencyCode);

    @Query("SELECT * FROM cash_movements WHERE referenceType = :referenceType "
            + "AND referenceId = :referenceId LIMIT 1")
    CashMovement getCashMovementByReference(String referenceType, String referenceId);

    @Query("SELECT * FROM invoice_lines WHERE invoiceId = :invoiceId")
    List<InvoiceLine> getInvoiceLines(String invoiceId);

    @Query("SELECT * FROM invoice_lines WHERE lineId = :lineId LIMIT 1")
    InvoiceLine getInvoiceLine(String lineId);

    @Query("SELECT l.* FROM invoice_lines l JOIN invoices i ON i.invoiceId = l.invoiceId "
            + "WHERE l.originalLineId = :originalLineId AND i.status = 'POSTED'")
    List<InvoiceLine> getPostedReturnLinesForOriginalLine(String originalLineId);


    @Query("SELECT COALESCE(SUM(l.quantity), 0) FROM invoice_lines l "
            + "JOIN invoices i ON i.invoiceId = l.invoiceId "
            + "WHERE l.originalLineId = :originalLineId AND i.status = 'POSTED'")
    long getReturnedQuantity(String originalLineId);

    /** Supports fractional returns and legacy invoices whose scaled snapshot is still zero. */
    @Query("SELECT COALESCE(SUM(CASE WHEN l.baseQuantityScaled > 0 THEN l.baseQuantityScaled "
            + "ELSE l.quantity * 1000000 END), 0) FROM invoice_lines l "
            + "JOIN invoices i ON i.invoiceId = l.invoiceId "
            + "WHERE l.originalLineId = :originalLineId AND i.status = 'POSTED'")
    long getReturnedQuantityScaled(String originalLineId);

    @Query("SELECT COALESCE(SUM(l.lineTotal), 0) FROM invoice_lines l "
            + "JOIN invoices i ON i.invoiceId = l.invoiceId "
            + "WHERE l.originalLineId = :originalLineId AND i.status = 'POSTED'")
    long getReturnedLineTotal(String originalLineId);

    @Query("SELECT * FROM payments WHERE idempotencyKey = :key LIMIT 1")
    Payment getPaymentByIdempotencyKey(String key);

    @Query("SELECT * FROM payments WHERE paymentId = :paymentId LIMIT 1")
    Payment getPayment(String paymentId);

    @Query("SELECT COUNT(*) FROM payments WHERE invoiceId = :invoiceId "
            + "AND paymentId != :paymentId AND createdAt > :createdAt")
    int countLaterPaymentsForInvoice(String invoiceId, String paymentId, long createdAt);

    @Query("SELECT COUNT(*) FROM invoices WHERE originalInvoiceId = :invoiceId "
            + "AND status = 'POSTED'")
    int countReturnsForInvoice(String invoiceId);

    @Query("SELECT settingValue FROM app_settings WHERE settingKey = :key LIMIT 1")
    String getSetting(String key);

    @Query("INSERT OR REPLACE INTO app_settings (settingKey, settingValue) VALUES (:key, :value)")
    void putSetting(String key, String value);

    @Query("SELECT * FROM app_settings WHERE settingKey LIKE :prefix || '%' ORDER BY settingKey")
    List<AppSetting> getSettingsByPrefix(String prefix);

    @Query("SELECT COUNT(*) FROM app_settings WHERE settingKey LIKE 'pending_sale:%'")
    int countPendingSaleDrafts();

    @Query("DELETE FROM app_settings WHERE settingKey = :key")
    int deleteSetting(String key);

    @Query("SELECT baseUnitsPerUnit FROM unit_conversions "
            + "WHERE itemId = :itemId AND unitId = :unitId LIMIT 1")
    Long getBaseUnitsPerUnit(String itemId, String unitId);

    @Query("SELECT COUNT(*) FROM legacy_archive WHERE dataset = :dataset")
    int countLegacyRecords(String dataset);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertLegacyRecord(LegacyRecord record);

    @Query("SELECT * FROM legacy_archive WHERE dataset = :dataset ORDER BY recordKey")
    List<LegacyRecord> getLegacyRecords(String dataset);
}
