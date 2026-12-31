package com.esmaeil.groceryapp;

import java.util.UUID;

public final class TenantIdentityProvider {
    public static final String TENANT_KEY = "sync.tenant_id";
    public static final String INSTALLATION_KEY = "sync.installation_id";
    public static final String BRANCH_KEY = "sync.branch_id";
    private TenantIdentityProvider() { }

    /** Explicit configuration: tenant and installation IDs are never silently defaulted. */
    public static void configure(AppDatabase database, String tenantId,
                                 String installationId, String branchId) {
        SyncIdentity identity = new SyncIdentity(tenantId, installationId, branchId);
        database.runInTransaction(() -> configureWithinTransaction(database, identity));
    }

    /** Explicit first-install operation; persists one generated installation UUID exactly once. */
    public static String initializeInstallation(AppDatabase database, String tenantId,
                                                String branchId) {
        if (tenantId == null || tenantId.trim().isEmpty())
            throw new IllegalArgumentException("tenantId is required");
        final String[] result = new String[1];
        database.runInTransaction(() -> {
            String stored = database.erpDao().getSetting(INSTALLATION_KEY);
            result[0] = stored == null || stored.trim().isEmpty()
                    ? UUID.randomUUID().toString() : stored.trim();
            configureWithinTransaction(database, new SyncIdentity(tenantId, result[0], branchId));
        });
        return result[0];
    }

    public static SyncIdentity requireIdentity(AppDatabase database) {
        return new SyncIdentity(database.erpDao().getSetting(TENANT_KEY),
                database.erpDao().getSetting(INSTALLATION_KEY),
                database.erpDao().getSetting(BRANCH_KEY));
    }

    private static void configureWithinTransaction(AppDatabase database, SyncIdentity identity) {
        String stored = database.erpDao().getSetting(INSTALLATION_KEY);
        if (stored != null && !stored.trim().isEmpty()
                && !stored.trim().equals(identity.installationId))
            throw new IllegalStateException("installationId is already bound to this installation");
        database.erpDao().putSetting(TENANT_KEY, identity.tenantId);
        database.erpDao().putSetting(INSTALLATION_KEY, identity.installationId);
        if (identity.branchId == null) database.erpDao().deleteSetting(BRANCH_KEY);
        else database.erpDao().putSetting(BRANCH_KEY, identity.branchId);
    }
}
