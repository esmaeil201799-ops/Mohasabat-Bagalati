package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;
import java.util.List;

@Dao
public interface AccountDao {
    @Insert
    void insertAccount(Account account);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertAccountIfMissing(Account account);

    @Query("SELECT a.* FROM accounts a WHERE NOT EXISTS (SELECT 1 FROM app_settings s "
            + "WHERE s.settingKey = 'archived_account:' || a.accountId "
            + "AND s.settingValue NOT LIKE 'RESTORED|%') ORDER BY a.accountName COLLATE NOCASE")
    List<Account> getAllAccounts();

    @Query("SELECT a.* FROM accounts a WHERE EXISTS (SELECT 1 FROM app_settings s "
            + "WHERE s.settingKey = 'archived_account:' || a.accountId "
            + "AND s.settingValue NOT LIKE 'RESTORED|%') ORDER BY a.accountName COLLATE NOCASE")
    List<Account> getArchivedAccounts();

    @Query("SELECT * FROM accounts WHERE accountId = :accountId LIMIT 1")
    Account getAccount(String accountId);

    @Query("UPDATE accounts SET accountName = :accountName WHERE accountId = :accountId")
    int updateAccountName(String accountId, String accountName);

    @Insert
    void insertJournalEntry(JournalEntry entry);

    @Update
    int updateJournalEntry(JournalEntry entry);

    @Insert
    void insertJournalLines(List<JournalLine> lines);

    @Query("SELECT a.accountId AS accountId, COALESCE(a.accountName, a.accountId) AS accountName, "
            + "a.accountType AS accountType, CASE WHEN a.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END AS currencyCode, "
            + "COALESCE(SUM(CASE WHEN je.isPosted = 1 THEN jl.debit ELSE 0 END), 0) AS totalDebit, "
            + "COALESCE(SUM(CASE WHEN je.isPosted = 1 THEN jl.credit ELSE 0 END), 0) AS totalCredit "
            + "FROM accounts a LEFT JOIN journal_lines jl ON jl.accountId = a.accountId "
            + "LEFT JOIN journal_entries je ON je.entryId = jl.entryId "
            + "GROUP BY a.accountId, a.accountName, a.accountType ORDER BY a.accountId COLLATE NOCASE")
    List<AccountBalanceRow> getPostedAccountBalances();

    @Query("SELECT je.date AS date, je.description AS description, je.referenceType AS referenceType, "
            + "je.referenceId AS referenceId, jl.debit AS debit, jl.credit AS credit "
            + "FROM journal_lines jl INNER JOIN journal_entries je ON je.entryId = jl.entryId "
            + "WHERE jl.accountId = :accountId AND je.isPosted = 1 ORDER BY je.date ASC, je.entryId ASC")
    List<AccountLedgerRow> getPostedAccountLedger(String accountId);

    /** Posted journal lines within [startInclusive, endExclusive), ordered by UTC ISO date. */
    @Query("SELECT je.entryId AS entryId, je.date AS date, je.description AS description, "
            + "je.referenceType AS referenceType, je.referenceId AS referenceId, "
            + "a.accountId AS accountId, a.accountName AS accountName, a.accountType AS accountType, "
            + "CASE WHEN a.accountId LIKE '%-SAR' THEN 'SAR' ELSE 'YER' END AS currencyCode, "
            + "jl.debit AS debit, jl.credit AS credit "
            + "FROM journal_lines jl INNER JOIN journal_entries je ON je.entryId = jl.entryId "
            + "INNER JOIN accounts a ON a.accountId = jl.accountId "
            + "WHERE je.isPosted = 1 AND je.date >= :startInclusive AND je.date < :endExclusive "
            + "ORDER BY je.date ASC, je.entryId ASC, jl.lineId ASC")
    List<PostedAccountLineRow> getPostedAccountLinesForPeriod(
            String startInclusive, String endExclusive);

    @Query("SELECT * FROM journal_entries WHERE entryId = :entryId LIMIT 1")
    JournalEntry getJournalEntry(String entryId);

    @Query("SELECT * FROM journal_entries WHERE referenceType = :referenceType "
            + "AND referenceId = :referenceId AND isPosted = 1 ORDER BY date DESC LIMIT 1")
    JournalEntry getPostedJournalEntryByReference(String referenceType, String referenceId);

    @Query("SELECT * FROM journal_lines WHERE entryId = :entryId ORDER BY lineId")
    List<JournalLine> getJournalLines(String entryId);

    @Query("SELECT * FROM journal_entries ORDER BY date DESC, entryId DESC LIMIT 500")
    List<JournalEntry> getJournalEntriesForReview();

    @Query("SELECT CASE WHEN EXISTS (SELECT 1 FROM invoices i "
            + "INNER JOIN return_reversals rr ON rr.originalReturnInvoiceId = i.invoiceId "
            + "WHERE i.journalEntryId = :entryId) OR EXISTS (SELECT 1 FROM invoices i "
            + "INNER JOIN posting_corrections pc ON pc.originalDocumentId = i.invoiceId "
            + "AND pc.originalDocumentType = 'INVOICE' "
            + "WHERE i.journalEntryId = :entryId AND pc.status = 'REVERSED') "
            + "THEN 1 ELSE 0 END")
    int isJournalEntryReversed(String entryId);

    @Query("SELECT COUNT(*) FROM journal_entries WHERE isPosted = 0")
    int countUnpostedJournalEntries();

    @Query("SELECT COUNT(*) FROM (SELECT je.entryId FROM journal_entries je "
            + "LEFT JOIN journal_lines jl ON jl.entryId = je.entryId "
            + "WHERE je.isPosted = 1 GROUP BY je.entryId "
            + "HAVING COUNT(jl.lineId) = 0 OR COALESCE(SUM(jl.debit), 0) != je.totalDebit "
            + "OR COALESCE(SUM(jl.credit), 0) != je.totalCredit "
            + "OR je.totalDebit != je.totalCredit)")
    int countUnbalancedPostedJournalEntries();
}
