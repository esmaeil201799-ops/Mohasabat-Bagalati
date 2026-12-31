package com.esmaeil.groceryapp;

/** Accepts a normal acknowledgement or a duplicate replay only for the exact payload hash. */
public final class OutboxAcknowledgementPolicy {
    private OutboxAcknowledgementPolicy() {}

    public static boolean confirmsSamePayload(OutboxEvent event, OutboxSyncResponse response) {
        return event != null && response != null
                && event.payloadHash != null
                && event.payloadHash.equals(response.acceptedPayloadHash);
    }

    public static boolean isAcknowledged(OutboxEvent event, OutboxSyncResponse response) {
        if (!confirmsSamePayload(event, response)) return false;
        return (response.httpStatus >= 200 && response.httpStatus < 300)
                || response.httpStatus == 409;
    }
}
