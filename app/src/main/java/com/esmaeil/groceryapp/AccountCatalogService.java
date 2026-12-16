package com.esmaeil.groceryapp;

/** Soft archive for chart-of-account entries; posted history remains immutable and queryable. */
public final class AccountCatalogService {
    private static final String ARCHIVE_PREFIX = "archived_account:";
    private final AppDatabase database;

    public AccountCatalogService(AppDatabase database) {
        this.database = database;
    }

    public void archiveAccount(String accountId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
        validate(accountId, reason);
        database.runInTransaction(() -> {
            Account account = database.accountDao().getAccount(accountId);
            if (account == null || accountId.startsWith("system-")) {
                throw new IllegalArgumentException("الحساب غير موجود أو حساب نظام لا يمكن إيقافه");
            }
            String key = ARCHIVE_PREFIX + accountId;
            String archiveState = database.erpDao().getSetting(key);
            if (archiveState != null && !archiveState.startsWith("RESTORED|")) {
                throw new IllegalStateException("الحساب موقوف مسبقاً");
            }
            long now = System.currentTimeMillis();
            database.erpDao().putSetting(key, actor.userId + "|" + now + "|" + reason.trim());
            AccountingAccounts.audit(database, actor.userId, "ARCHIVE", "ACCOUNT",
                    accountId, reason.trim(), now);
        });
    }

    public void restoreAccount(String accountId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
        validate(accountId, reason);
        database.runInTransaction(() -> {
            String key = ARCHIVE_PREFIX + accountId;
            String archiveState = database.erpDao().getSetting(key);
            if (archiveState == null || archiveState.startsWith("RESTORED|")) {
                throw new IllegalStateException("الحساب غير موجود في الأرشيف");
            }
            long now = System.currentTimeMillis();
            database.erpDao().putSetting(key, "RESTORED|" + actor.userId + "|" + now + "|" + reason.trim());
            AccountingAccounts.audit(database, actor.userId, "RESTORE", "ACCOUNT",
                    accountId, reason.trim(), now);
        });
    }

    private static void validate(String accountId, String reason) {
        if (accountId == null || accountId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الحساب وسبب الإجراء مطلوبان");
        }
    }
}
