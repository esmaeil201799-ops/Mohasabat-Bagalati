package com.esmaeil.groceryapp;

import android.os.Bundle;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.Typeface;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AccountBalancesActivity extends AppCompatActivity {
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private AppDatabase database;
    private volatile boolean destroyed;
    private LinearLayout table;
    private TextView status;
    private TextView totals;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            finish();
            return;
        }
        buildScreen();
        loadBalances();
    }

    private void buildScreen() {
        ScrollView vertical = new ScrollView(this);
        vertical.setBackgroundColor(getColor(R.color.ui_background));
        vertical.setFillViewport(true);
        vertical.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("ميزان المراجعة ودفتر الأستاذ — أرصدة جميع الحسابات");
        title.setTextSize(22);
        title.setTextColor(getColor(R.color.ui_primary_dark));
        title.setGravity(Gravity.RIGHT);
        title.setPadding(0, 0, 0, dp(8));
        content.addView(title);

        TextView explanation = new TextView(this);
        explanation.setText("يعرض إجمالي المدين والدائن والفرق لكل عملة من القيود المرحلة فقط. اضغط على الحساب لفتح دفتر الأستاذ التفصيلي؛ لا تُخلط أرصدة YER وSAR.");
        explanation.setTextSize(14);
        explanation.setTextColor(getColor(R.color.ui_text_secondary));
        explanation.setPadding(0, 0, 0, dp(12));
        content.addView(explanation);

        status = new TextView(this);
        status.setText("جارٍ قراءة دفتر الأستاذ...");
        status.setBackgroundResource(R.drawable.bg_ui_card);
        status.setPadding(dp(14), dp(12), dp(14), dp(12));
        status.setTextSize(15);
        content.addView(status);

        totals = new TextView(this);
        totals.setTextSize(15);
        totals.setTextColor(getColor(R.color.ui_primary_dark));
        totals.setPadding(0, dp(10), 0, dp(12));
        content.addView(totals);

        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        horizontal.setFillViewport(false);
        horizontal.setHorizontalScrollBarEnabled(true);
        table = new LinearLayout(this);
        table.setOrientation(LinearLayout.VERTICAL);
        table.setMinimumWidth(dp(680));
        horizontal.addView(table);
        content.addView(horizontal, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView footer = new TextView(this);
        footer.setText("تنبيه: لا تُجمع أرصدة الريال اليمني والريال السعودي في رقم واحد.");
        footer.setTextColor(getColor(R.color.ui_warning_text));
        footer.setPadding(0, dp(14), 0, dp(8));
        content.addView(footer);

        vertical.addView(content);
        setContentView(vertical);
    }

    private void loadBalances() {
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
                List<AccountBalanceRow> rows = opened.accountDao().getPostedAccountBalances();
                if (!destroyed) {
                    runOnUiThread(() -> {
                        if (!destroyed && !isFinishing() && !isDestroyed()) render(rows);
                    });
                }
            } catch (RuntimeException exception) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) {
                    runOnUiThread(() -> {
                        if (destroyed || isFinishing() || isDestroyed()) return;
                        status.setText("تعذر تحميل دفتر الأستاذ: " + safeMessage(exception));
                        Toast.makeText(this, "تحقق من صلاحية عرض التقارير المالية",
                                Toast.LENGTH_LONG).show();
                    });
                }
            }
        });
    }

    private void render(List<AccountBalanceRow> rows) {
        table.removeAllViews();
        addRow(new String[]{"الحساب", "العملة", "إجمالي مدين", "إجمالي دائن", "الصافي (مدين − دائن)"}, true);
        Map<String, long[]> sums = new LinkedHashMap<>();
        for (AccountBalanceRow row : rows) {
            addAccountRow(row);
            long[] values = sums.get(row.currencyCode);
            if (values == null) {
                values = new long[2];
                sums.put(row.currencyCode, values);
            }
            values[0] = FinancialMath.add(values[0], row.totalDebit);
            values[1] = FinancialMath.add(values[1], row.totalCredit);
        }
        StringBuilder totalText = new StringBuilder("إجماليات دفتر الأستاذ حسب العملة:\n");
        for (Map.Entry<String, long[]> entry : sums.entrySet()) {
            totalText.append(MoneyCurrency.displayName(entry.getKey())).append(" — مدين: ")
                    .append(entry.getValue()[0]).append(" | دائن: ")
                    .append(entry.getValue()[1]).append(" | الفرق: ")
                    .append(FinancialMath.subtract(entry.getValue()[0], entry.getValue()[1])).append('\n');
        }
        totals.setText(totalText.toString());
        status.setText(rows.isEmpty() ? "لا توجد حسابات مسجلة." : "عدد الحسابات: " + rows.size());
    }

    private void addAccountRow(AccountBalanceRow row) {
        LinearLayout line = rowContainer(false);
        addCell(line, row.accountName == null ? row.accountId : row.accountName, 2.1f);
        addCell(line, MoneyCurrency.displayName(row.currencyCode), 0.8f);
        addCell(line, Long.toString(row.totalDebit), 1.2f);
        addCell(line, Long.toString(row.totalCredit), 1.2f);
        long net = row.netDebit();
        addCell(line, FinancialMath.absoluteForDisplay(net) + (net > 0 ? " مدين" : net < 0 ? " دائن" : " متزن"), 1.4f);
        line.setBackgroundColor(getColor(R.color.ui_surface));
        line.setOnClickListener(view -> showLedger(row));
        table.addView(line);
    }

    private void addRow(String[] values, boolean header) {
        LinearLayout line = rowContainer(header);
        float[] weights = {2.1f, 0.8f, 1.2f, 1.2f, 1.4f};
        for (int i = 0; i < values.length; i++) addCell(line, values[i], weights[i]);
        table.addView(line);
    }

    private LinearLayout rowContainer(boolean header) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(5), dp(10), dp(5), dp(10));
        row.setBackgroundColor(header ? getColor(R.color.ui_surface_variant) : getColor(R.color.ui_surface));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(1);
        row.setLayoutParams(params);
        return row;
    }

    private void addCell(LinearLayout row, String value, float weight) {
        TextView cell = new TextView(this);
        cell.setText(value);
        cell.setTextSize(13);
        cell.setTextColor(getColor(R.color.ui_text_primary));
        if (value.matches("[-+]?\\d.*")) cell.setTypeface(Typeface.MONOSPACE);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(3), dp(3), dp(3), dp(3));
        row.addView(cell, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight));
    }

    private void showLedger(AccountBalanceRow account) {
        status.setText("جارٍ تحميل حركات " + account.accountName + "...");
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                List<AccountLedgerRow> rows =
                        database.accountDao().getPostedAccountLedger(account.accountId);
                ArrayList<String> labels = new ArrayList<>();
                long debit = 0;
                long credit = 0;
                for (AccountLedgerRow row : rows) {
                    debit = FinancialMath.add(debit, row.debit);
                    credit = FinancialMath.add(credit, row.credit);
                    labels.add((row.date == null ? "—" : row.date) + " — "
                            + (row.description == null ? "حركة محاسبية" : row.description)
                            + "\\nمدين: " + row.debit + " | دائن: " + row.credit
                            + " " + MoneyCurrency.displayName(account.currencyCode)
                            + "\\nالمصدر: " + (row.referenceType == null ? "—" : row.referenceType)
                            + " / " + (row.referenceId == null ? "—" : row.referenceId));
                }
                long net = FinancialMath.subtract(debit, credit);
                String summary = "الحساب: " + account.accountName + "\\n"
                        + "العملة: " + MoneyCurrency.displayName(account.currencyCode)
                        + "\\nالإجمالي — مدين: " + debit + " | دائن: " + credit
                        + " | الصافي: " + FinancialMath.absoluteForDisplay(net)
                        + (net > 0 ? " مدين" : net < 0 ? " دائن" : " متزن");
                runOnUiThread(() -> new AlertDialog.Builder(this)
                        .setTitle("حركة الحساب — اختر الحركة لفتح مصدرها")
                        .setMessage(summary)
                        .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                            AccountLedgerRow selected = rows.get(which);
                            if (selected.referenceType == null || selected.referenceId == null
                                    || selected.referenceId.trim().isEmpty()) {
                                Toast.makeText(this, "لا يوجد مرجع مستند لهذه الحركة",
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            startActivity(new Intent(this, SourceDocumentActivity.class)
                                    .putExtra("sourceType", selected.referenceType)
                                    .putExtra("sourceId", selected.referenceId));
                        })
                        .setPositiveButton("إغلاق", null)
                        .show());
            } catch (RuntimeException exception) {
                runOnUiThread(() -> status.setText("تعذر قراءة الحركات: " + safeMessage(exception)));
            }
        });
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private static String safeMessage(Exception exception) {
        return exception.getMessage() == null ? "خطأ غير محدد" : exception.getMessage();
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
