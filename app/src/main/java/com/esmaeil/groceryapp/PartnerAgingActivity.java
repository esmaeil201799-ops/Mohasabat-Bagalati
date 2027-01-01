package com.esmaeil.groceryapp;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PartnerAgingActivity extends AppCompatActivity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile boolean destroyed;
    private AppDatabase database;
    private TextView report;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) { finish(); return; }
        buildScreen();
        executor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                SessionManager.require(opened, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                database = opened;
                PartnerAgingService.AgingReport aging =
                        new PartnerAgingService(opened).build(System.currentTimeMillis());
                String rendered = render(aging);
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) report.setText(rendered);
                });
            } catch (RuntimeException exception) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) {
                        report.setText("تعذر تحميل أعمار الديون: "
                                + (exception.getMessage() == null ? "خطأ غير محدد" : exception.getMessage()));
                    }
                });
            }
        });
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutDirection(ViewGroup.LAYOUT_DIRECTION_RTL);
        scroll.setBackgroundColor(getColor(R.color.ui_background));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(ViewGroup.LAYOUT_DIRECTION_RTL);
        int padding = (int) (18 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("أعمار ديون العملاء والموردين");
        title.setTextSize(22);
        title.setTextColor(getColor(R.color.ui_primary_dark));
        title.setPadding(0, 0, 0, padding);
        content.addView(title);
        report = new TextView(this);
        report.setText("جارٍ تجميع الفواتير المرحلة...");
        report.setTextSize(16);
        report.setTextColor(getColor(R.color.ui_text_primary));
        report.setBackgroundResource(R.drawable.bg_ui_card);
        report.setPadding(padding, padding, padding, padding);
        content.addView(report, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(content);
        setContentView(scroll);
    }

    private static String render(PartnerAgingService.AgingReport aging) {
        String[] labels = {"0–30 يوماً", "31–60 يوماً", "61–90 يوماً", "أكثر من 90 يوماً"};
        StringBuilder out = new StringBuilder("الأرصدة المتبقية من الفواتير المرحلة فقط.\n"
                + "لا يتم جمع YER وSAR معاً.\n\n");
        for (PartnerAgingService.AgingTotals row : aging.rows) {
            out.append(BusinessPartner.TYPE_CUSTOMER.equals(row.partnerType)
                    ? "ذمم العملاء" : "ذمم الموردين").append(" — ")
                    .append(row.currencyCode).append('\n');
            for (int i = 0; i < labels.length; i++) {
                out.append(labels[i]).append(": ").append(row.amounts[i])
                        .append(" (").append(row.invoiceCounts[i]).append(" فاتورة)\n");
            }
            out.append("الإجمالي: ").append(row.total).append(" ")
                    .append(row.currencyCode).append("\n\n");
        }
        return out.toString();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        executor.execute(() -> {
            if (database != null) {
                try { database.close(); } finally { database = null; }
            }
        });
        executor.shutdown();
        super.onDestroy();
    }
}
