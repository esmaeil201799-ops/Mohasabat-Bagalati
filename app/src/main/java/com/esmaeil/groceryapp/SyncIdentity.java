package com.esmaeil.groceryapp;

public final class SyncIdentity {
    public final String tenantId;
    public final String installationId;
    public final String branchId;
    public SyncIdentity(String tenantId, String installationId, String branchId) {
        require(tenantId, "tenantId"); require(installationId, "installationId");
        this.tenantId = tenantId.trim(); this.installationId = installationId.trim();
        this.branchId = branchId == null || branchId.trim().isEmpty() ? null : branchId.trim();
    }
    private static void require(String value, String field) {
        if (value == null || value.trim().isEmpty())
            throw new IllegalArgumentException(field + " is required for Outbox operations");
    }
}
