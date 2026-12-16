package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "item_barcodes",
        foreignKeys = @ForeignKey(entity = InventoryItem.class, parentColumns = "itemId",
                childColumns = "itemId", onDelete = ForeignKey.RESTRICT),
        indices = {@Index(value = "barcode", unique = true), @Index("itemId")})
public class ItemBarcode {
    @PrimaryKey
    @NonNull
    public String barcodeId = "";
    @NonNull
    public String itemId = "";
    @NonNull
    public String barcode = "";
    @ColumnInfo(defaultValue = "1")
    public boolean isActive = true;
    @ColumnInfo(defaultValue = "0")
    public long createdAt;
}
