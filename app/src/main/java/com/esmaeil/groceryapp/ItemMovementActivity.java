package com.esmaeil.groceryapp;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only inventory control report. All Room reads run on a background executor. */
public final class ItemMovementActivity extends AppCompatActivity {
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private final List<ItemMovementRow> allRows = new ArrayList<>();
    private AppDatabase database;
    private LinearLayout results;
    private LinearLayout details;
    private EditText search;
    private Spinner movementFilter;
    private volatile boolean destroyed;
    private long searchGeneration;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!SessionManager.hasSession()) {
            finish();
            return;
        }
        setContentView(R.layout.activity_item_movement);
        search = findViewById(R.id.etMovementSearch);
        results = findViewById(R.id.itemMovementResults);
        details = findViewById(R.id.itemMovementDetails);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                details.setVisibility(View.GONE);
                loadItems(s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        initializeDatabase();
    }

    private void initializeDatabase() {
        databaseExecutor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                if (destroyed) {
                    opened.close();
                    return;
                }
                database = opened;
                SessionManager.require(opened, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) loadItems("");
                });
            } catch (RuntimeException failure) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) runOnUiThread(() -> showError("تعذر فتح تقرير حركة الأصناف", failure));
            }
        });
    }

    private void loadItems(String query) {
        final String requested = query == null ? "" : query.trim();
        final long generation = ++searchGeneration;
        databaseExecutor.execute(() -> {
            try {
                if (destroyed || database == null) return;
                SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                List<InventoryItem> items = database.inventoryDao().searchItems(requested);
                List<String> unitNames = new ArrayList<>();
                for (InventoryItem item : items) {
                    String unit = item.baseUnitId == null ? null
                            : database.inventoryDao().getUnitName(item.baseUnitId);
                    unitNames.add(unit == null ? "" : unit);
                }
                runOnUiThread(() -> {
                    if (destroyed || generation != searchGeneration || isFinishing() || isDestroyed()) return;
                    results.removeAllViews();
                    if (items.isEmpty()) {
                        results.addView(text("لا توجد أصناف مطابقة للبحث.", 14,
                                R.color.ui_text_secondary, false));
                        return;
                    }
                    for (int index = 0; index < items.size(); index++) {
                        InventoryItem item = items.get(index);
                        TextView card = text(item.itemName + "\nالمتوفر: "
                                + quantity(item.quantityScaled) + " " + unitNames.get(index)
                                + "     العملة: " + item.currencyCode, 15,
                                R.color.ui_text_primary, true);
                        card.setBackgroundResource(R.drawable.bg_ui_card);
                        card.setPadding(dp(14), dp(12), dp(14), dp(12));
                        card.setLayoutParams(new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
                        lp.bottomMargin = dp(7);
                        card.setLayoutParams(lp);
                        card.setOnClickListener(v -> loadItemDetails(item));
                        results.addView(card);
                    }
                });
            } catch (RuntimeException failure) {
                if (!destroyed) runOnUiThread(() -> showError("تعذر البحث عن الأصناف", failure));
            }
        });
    }

    private void loadItemDetails(InventoryItem item) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                InventoryItem current = database.inventoryDao().getItem(item.itemId);
                if (current == null) throw new IllegalStateException("الصنف لم يعد موجوداً");
                ItemMovementSummary summary = database.inventoryDao()
                        .getItemMovementSummary(item.itemId);
                List<ItemMovementRow> rows = database.inventoryDao()
                        .getItemMovementRows(item.itemId);
                List<ItemStockMovementRow> ledgerRows = database.inventoryDao()
                        .getNonInvoiceItemMovements(item.itemId);
                String unitName = database.inventoryDao().getUnitName(current.baseUnitId);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    allRows.clear();
                    if (rows != null) allRows.addAll(rows);
                    if (ledgerRows != null) {
                        for (ItemStockMovementRow movement : ledgerRows) {
                            ItemMovementRow row = new ItemMovementRow();
                            row.invoiceId = movement.referenceId;
                            row.sourceType = movement.sourceType;
                            row.movementLabel = "OPENING_STOCK".equals(movement.movementType)
                                    ? "رصيد افتتاحي" : "STOCK_ADJUSTMENT".equals(movement.movementType)
                                    ? "تسوية جرد" : "RETURN_REVERSAL".equals(movement.movementType)
                                    ? "عكس مرتجع" : movement.movementType;
                            row.counterpartyName = "—";
                            row.issuedAt = movement.issuedAt;
                            row.recordedAt = movement.date;
                            row.quantityScaled = movement.quantityChangeScaled != 0
                                    ? movement.quantityChangeScaled
                                    : movement.quantityChange * QuantityMath.SCALE;
                            row.unitName = unitName == null ? "" : unitName;
                            row.currencyCode = movement.currencyCode;
                            allRows.add(row);
                        }
                    }
                    Collections.sort(allRows, (left, right) -> Long.compare(right.issuedAt, left.issuedAt));
                    renderDetails(current, summary, unitName);
                });
            } catch (RuntimeException failure) {
                runOnUiThread(() -> showError("تعذر تحميل حركة الصنف", failure));
            }
        });
    }

    private void renderDetails(InventoryItem item, ItemMovementSummary summary, String unitName) {
        details.setVisibility(View.VISIBLE);
        details.removeAllViews();
        details.addView(card(text(item.itemName, 21, R.color.ui_primary_dark, true)));
        details.addView(text("الرصيد الحالي: " + quantity(item.quantityScaled) + " "
                + (unitName == null ? "" : unitName) + "  •  " + item.currencyCode,
                16, R.color.ui_text_primary, true));
        LinearLayout totals = new LinearLayout(this);
        totals.setOrientation(LinearLayout.VERTICAL);
        totals.setBackgroundResource(R.drawable.bg_ui_card);
        totals.setPadding(dp(14), dp(10), dp(14), dp(10));
        totals.addView(text("ملخص الحركة الإجمالية", 17, R.color.ui_primary_dark, true));
        totals.addView(summaryLine("رصيد افتتاحي", summary.openingQuantityScaled, unitName));
        totals.addView(summaryLine("مشتريات واردة", summary.purchasedQuantityScaled, unitName));
        totals.addView(summaryLine("مبيعات", summary.soldQuantityScaled, unitName));
        totals.addView(summaryLine("إجمالي مرتجعات البيع المسجلة", summary.returnedQuantityScaled, unitName));
        totals.addView(summaryLine("مرتجعات شراء", summary.purchaseReturnedQuantityScaled, unitName));
        totals.addView(summaryLine("صافي تسويات الجرد", summary.adjustmentQuantityScaled, unitName));
        totals.addView(summaryLine("صافي حركة سجل المخزون", summary.netMovementScaled, unitName));
        LinearLayout.LayoutParams totalLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        totalLp.topMargin = dp(10);
        details.addView(totals, totalLp);

        details.addView(text("الحركة التفصيلية", 18, R.color.ui_primary_dark, true));
        movementFilter = new Spinner(this);
        String[] filters = {"كل الحركات", "المبيعات النقدية", "المبيعات الآجلة",
                "المشتريات", "المرتجعات", "الرصيد الافتتاحي والتسويات"};
        movementFilter.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, filters));
        details.addView(movementFilter);
        LinearLayout rowsContainer = new LinearLayout(this);
        rowsContainer.setOrientation(LinearLayout.VERTICAL);
        rowsContainer.setTag("movement_rows");
        details.addView(rowsContainer);
        movementFilter.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                                 int position, long id) {
                renderRows(rowsContainer, position);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        renderRows(rowsContainer, movementFilter.getSelectedItemPosition());
        details.addView(text("ملاحظة: التقارير تعرض المستندات المرحلة فقط، وتُبقي المرتجعات مرتبطة بمراجعها. لا يتم تعديل رصيد الصنف من هذه الشاشة.",
                12, R.color.ui_text_secondary, false));
    }

    private void renderRows(LinearLayout container, int filter) {
        container.removeAllViews();
        int shown = 0;
        for (ItemMovementRow row : allRows) {
            if (!matches(row, filter)) continue;
            shown++;
            String date = row.issuedAt > 0
                    ? new SimpleDateFormat("yyyy-MM-dd  HH:mm", Locale.ROOT)
                    .format(new Date(row.issuedAt))
                    : (row.recordedAt == null ? "—" : row.recordedAt);
            String quantity = quantity(row.quantityScaled) + " "
                    + (row.unitName == null ? "" : row.unitName);
            String amount = row.lineTotal == 0 ? "—" : row.lineTotal + " " + row.currencyCode;
            TextView entry = text(row.movementLabel + "\n"
                    + "الطرف: " + row.counterpartyName + "\n"
                    + "التاريخ: " + date + "\n"
                    + "الكمية: " + quantity + "    القيمة: " + amount + "\n"
                    + "مرجع المستند: " + row.invoiceId,
                    14, R.color.ui_text_primary, false);
            entry.setBackgroundResource(R.drawable.bg_ui_card);
            entry.setPadding(dp(13), dp(11), dp(13), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(7);
            entry.setOnClickListener(v -> {
                Intent source = new Intent(this, SourceDocumentActivity.class);
                source.putExtra("sourceType", row.sourceType);
                source.putExtra("sourceId", row.invoiceId);
                startActivity(source);
            });
            container.addView(entry, lp);
        }
        if (shown == 0) {
            container.addView(text("لا توجد حركات ضمن هذا التصنيف.", 14,
                    R.color.ui_text_secondary, false));
        }
    }

    private boolean matches(ItemMovementRow row, int filter) {
        if (filter == 0) return true;
        if (filter == 1) return "بيع نقدي".equals(row.movementLabel);
        if (filter == 2) return "بيع آجل".equals(row.movementLabel);
        if (filter == 3) return "شراء".equals(row.movementLabel);
        if (filter == 4) return row.movementLabel != null && row.movementLabel.contains("مرتجع");
        return "رصيد افتتاحي".equals(row.movementLabel) || "تسوية جرد".equals(row.movementLabel);
    }

    private TextView summaryLine(String label, long scaled, String unitName) {
        return text(label + ": " + quantity(scaled) + " " + (unitName == null ? "" : unitName),
                14, R.color.ui_text_primary, false);
    }

    private LinearLayout card(TextView title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_ui_card);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.addView(title);
        return box;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(getColor(color));
        view.setTypeface(null, bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        view.setGravity(android.view.Gravity.RIGHT);
        view.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return view;
    }

    private String quantity(long scaled) {
        return QuantityMath.fromScaled(scaled).stripTrailingZeros().toPlainString();
    }

    private void showError(String title, RuntimeException failure) {
        if (isFinishing() || isDestroyed()) return;
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(title).setMessage(failure.getMessage() == null
                        ? "حدث خطأ غير متوقع؛ لم يتم تعديل البيانات." : failure.getMessage())
                .setPositiveButton("حسناً", null).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        databaseExecutor.execute(() -> {
            if (database != null) {
                try { database.close(); } finally { database = null; }
            }
        });
        databaseExecutor.shutdown();
        super.onDestroy();
    }
}
