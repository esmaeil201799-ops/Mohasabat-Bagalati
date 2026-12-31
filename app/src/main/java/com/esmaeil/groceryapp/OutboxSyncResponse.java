package com.esmaeil.groceryapp;

/** Server acknowledgement. acceptedPayloadHash is mandatory for replay/conflict safety. */
public final class OutboxSyncResponse {
    public final int httpStatus;
    public final String acceptedPayloadHash;
    public final Long serverVersion;
    public final String serverReceipt;

    public OutboxSyncResponse(int httpStatus, String acceptedPayloadHash,
                              Long serverVersion, String serverReceipt) {
        this.httpStatus = httpStatus;
        this.acceptedPayloadHash = acceptedPayloadHash;
        this.serverVersion = serverVersion;
        this.serverReceipt = serverReceipt;
    }
}
