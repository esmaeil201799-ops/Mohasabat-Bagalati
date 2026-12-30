package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "journal_entries",
        foreignKeys = @ForeignKey(entity = WorkShift.class, parentColumns = "shiftId",
                childColumns = "shiftId", onDelete = ForeignKey.RESTRICT),
        indices = {@Index("sourceType"), @Index("sourceId"), @Index("referenceNumber"),
                @Index("shiftId")})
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
    public String shiftId;
    public long totalDebit;
    public long totalCredit;
    public boolean isPosted;
}
