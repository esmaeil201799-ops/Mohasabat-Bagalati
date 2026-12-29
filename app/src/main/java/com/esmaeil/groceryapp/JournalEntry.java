package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "journal_entries", indices = {
        @Index("sourceType"), @Index("sourceId"), @Index("referenceNumber")
})
public class JournalEntry {
    @PrimaryKey
    @NonNull
    public String entryId;
    public String date;
    public String description;
    public String referenceType;
    public String referenceId;
    public String sourceType;
    public String sourceId;
    public String referenceNumber;
    public long totalDebit;
    public long totalCredit;
    public boolean isPosted;
}
