package com.esmaeil.groceryapp;

import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.text.Html;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SourceDocumentActivity extends AppCompatActivity {
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private AppDatabase database;
    private TextView content;
    private WebView printWebView;
    private volatile boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            finish();
            return;
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.ui_background));
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        column.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("المستند المصدر للحركة المحاسبية");
        title.setTextSize(21);
        title.setTextColor(getColor(R.color.ui_primary_dark));
        column.addView(title);
        Button printButton = new Button(this);
        printButton.setText("طباعة المستند / حفظ PDF");
        printButton.setOnClickListener(view -> printCurrentDocument());
        column.addView(printButton);
        content = new TextView(this);
        content.setTextSize(15);
        content.setText("جارٍ تحميل المستند وقيوده المرحلة...");
        content.setTextColor(getColor(R.color.ui_text_primary));
        content.setBackgroundResource(R.drawable.bg_ui_card);
        content.setPadding(padding, padding, padding, padding);
        column.addView(content);
        scroll.addView(column);
        setContentView(scroll);
        String sourceType = getIntent().getStringExtra("sourceType");
        String sourceId = getIntent().getStringExtra("sourceId");
        databaseExecutor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                if (destroyed) {
                    opened.close();
                    return;
                }
                database = opened;
                loadSource(sourceType, sourceId);
            } catch (RuntimeException exception) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) {
                        content.setText("تعذر فتح المستند المصدر: "
                                + (exception.getMessage() == null ? "خطأ غير محدد" : exception.getMessage()));
                    }
                });
            }
        });
    }

    private void loadSource(String sourceType, String sourceId) {
        try {
            SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
            if (sourceType == null || sourceId == null || sourceId.trim().isEmpty()) {
                throw new IllegalArgumentException("مرجع المستند غير صالح");
            }
            Invoice invoice = database.erpDao().getInvoice(sourceId);
            Payment payment = database.erpDao().getPayment(sourceId);
            if (payment == null) {
                payment = database.erpDao().getPaymentByIdempotencyKey(sourceId);
            }
            if ("PAYMENT_REVERSAL".equals(sourceType)) {
                Payment reversal = database.erpDao().getPaymentByIdempotencyKey(
                        "PAYMENT_REVERSAL:" + sourceId);
                if (reversal != null) payment = reversal;
            }
            JournalEntry entry = null;
            if (invoice != null && invoice.journalEntryId != null) {
                entry = database.accountDao().getJournalEntry(invoice.journalEntryId);
            } else if (payment != null && payment.journalEntryId != null) {
                entry = database.accountDao().getJournalEntry(payment.journalEntryId);
            } else {
                entry = database.accountDao()
                        .getPostedJournalEntryByReference(sourceType, sourceId);
            }
            if (entry == null || !entry.isPosted) {
                throw new IllegalStateException("لم يُعثر على قيد مرحّل مطابق لهذا المرجع");
            }
            StringBuilder output = new StringBuilder();
            output.append("نوع المصدر: ").append(sourceType).append('\n')
                    .append("رقم المصدر: ").append(sourceId).append('\n')
                    .append("تاريخ القيد: ").append(entry.date).append('\n')
                    .append("الوصف: ").append(entry.description).append("\n")
                    .append("إجمالي مدين: ").append(entry.totalDebit)
                    .append(" | إجمالي دائن: ").append(entry.totalCredit).append("\n")
                    .append("الحالة: مرحّل ومتوازن\n\n");
            if (invoice != null) {
                String humanNumber = InvoiceNumberService.getNumber(database, invoice.invoiceId);
                output.append("رقم الفاتورة: ")
                        .append(humanNumber == null ? invoice.invoiceId : humanNumber).append('\n')
                        .append("نوع المستند: ").append(invoice.type).append('\n')
                        .append("العملة: ").append(MoneyCurrency.displayName(invoice.currencyCode)).append('\n')
                        .append("الإجمالي: ").append(invoice.total)
                        .append(" | المدفوع: ").append(invoice.paid).append('\n')
                        .append("حالة السداد: ").append(invoice.paymentStatus).append('\n');
                if (invoice.partnerId != null) {
                    BusinessPartner partner = database.erpDao().getPartner(invoice.partnerId);
                    output.append("العميل أو المورد: ")
                            .append(partner == null ? invoice.partnerId : partner.name).append('\n');
                } else if ("SALE_CASH".equals(invoice.type)) {
                    output.append("لم يتم ربط الفاتورة بحساب عميل؛ لم يُحتسب رصيد عميل لهذه العملية.").append('\n');
                }
                if (invoice.originalInvoiceId != null) {
                    output.append("الفاتورة الأصلية: ").append(invoice.originalInvoiceId).append('\n');
                }
                output.append("\nتفاصيل الأصناف:\n");
                for (InvoiceLine line : database.erpDao().getInvoiceLines(invoice.invoiceId)) {
                    InventoryItem item = database.inventoryDao().getItem(line.itemId);
                    long baseScaled = line.baseQuantityScaled > 0 ? line.baseQuantityScaled
                            : QuantityMath.toScaled(java.math.BigDecimal.valueOf(line.quantity));
                    output.append("• ").append(item == null ? line.itemId : item.itemName)
                            .append(" — ").append(QuantityMath.fromScaled(baseScaled)
                                    .stripTrailingZeros().toPlainString())
                            .append(' ').append(line.selectedUnitName == null
                                    ? "بالوحدة الأساسية" : line.selectedUnitName)
                            .append(" — القيمة: ").append(line.lineTotal).append('\n');
                }
            }
            if (payment != null) {
                output.append("نوع السند: ")
                        .append("IN".equals(payment.direction) ? "سند قبض"
                                : "OUT".equals(payment.direction) ? "سند صرف / سداد" : "سند عكس")
                        .append('\n')
                        .append("رقم السند: ").append(payment.paymentId).append('\n')
                        .append("العملة: ").append(MoneyCurrency.displayName(payment.currencyCode)).append('\n')
                        .append("المبلغ: ").append(payment.amount).append('\n');
                if (payment.discount > 0) {
                    output.append("خصم التسوية: ").append(payment.discount).append('\n');
                }
                if (payment.partnerId != null) {
                    BusinessPartner partner = database.erpDao().getPartner(payment.partnerId);
                    output.append("العميل أو المورد: ")
                            .append(partner == null ? payment.partnerId : partner.name).append('\n');
                }
            }
            output.append("\nسطور القيد:\n");
            List<JournalLine> lines = database.accountDao().getJournalLines(entry.entryId);
            for (JournalLine line : lines) {
                Account account = database.accountDao().getAccount(line.accountId);
                output.append("• ").append(account == null ? line.accountId : account.accountName)
                        .append(" — مدين: ").append(line.debit)
                        .append(" | دائن: ").append(line.credit);
                if (line.partnerId != null) {
                    BusinessPartner partner = database.erpDao().getPartner(line.partnerId);
                    output.append(" — ").append(partner == null ? line.partnerId : partner.name);
                }
                output.append('\n');
            }
            String balancePartnerId = invoice != null ? invoice.partnerId
                    : payment != null ? payment.partnerId : null;
            if (balancePartnerId != null) {
                appendPartnerBalanceSnapshot(output, balancePartnerId, entry.entryId);
            }
            String result = output.toString();
            if (!destroyed) runOnUiThread(() -> {
                if (!destroyed && !isFinishing() && !isDestroyed()) content.setText(result);
            });
        } catch (RuntimeException exception) {
            if (!destroyed) runOnUiThread(() -> {
                if (!destroyed && !isFinishing() && !isDestroyed()) {
                    content.setText("تعذر فتح المستند المصدر: "
                            + (exception.getMessage() == null ? "خطأ غير محدد" : exception.getMessage()));
                }
            });
        }
    }

    private void appendPartnerBalanceSnapshot(StringBuilder output, String partnerId,
                                              String journalEntryId) {
        PartnerBalanceSnapshot snapshot = new PartnerBalanceService(database)
                .getSnapshotAtEntry(partnerId, journalEntryId);
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null) throw new IllegalStateException("العميل أو المورد المرتبط بالمستند غير موجود");
        output.append("\n================================\n")
                .append("رصيد ").append(partner.name)
                .append(" قبل الحركة وبعدها (من القيود المرحلة)\n");
        for (String currency : new String[]{MoneyCurrency.YER, MoneyCurrency.SAR}) {
            long previous = snapshot.previous.get(currency);
            long current = snapshot.current.get(currency);
            output.append(currency).append(" — الرصيد السابق: ")
                    .append(FinancialMath.absoluteForDisplay(previous)).append(' ')
                    .append(PartnerBalanceService.balanceLabel(partner.type, previous))
                    .append(" | الرصيد الحالي: ")
                    .append(FinancialMath.absoluteForDisplay(current)).append(' ')
                    .append(PartnerBalanceService.balanceLabel(partner.type, current))
                    .append('\n');
        }
        output.append("================================\n");
    }

    private void printCurrentDocument() {
        if (content == null || content.getText() == null
                || content.getText().toString().trim().isEmpty()
                || content.getText().toString().startsWith("جارٍ")) {
            return;
        }
        String escaped = Html.escapeHtml(content.getText());
        String html = "<html><head><meta charset='utf-8'><style>"
                + "body{font-family:sans-serif;direction:rtl;text-align:right;padding:24px;}"
                + "pre{white-space:pre-wrap;font-size:12pt;line-height:1.7;}"
                + "</style></head><body><h2>محاسبة بقالتي</h2><pre>"
                + escaped + "</pre></body></html>";
        printWebView = new WebView(this);
        printWebView.getSettings().setJavaScriptEnabled(false);
        printWebView.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                if (destroyed || isFinishing() || isDestroyed()) return;
                PrintManager manager = (PrintManager) getSystemService(PRINT_SERVICE);
                if (manager == null) return;
                try {
                    manager.print("محاسبة بقالتي - المستند",
                            view.createPrintDocumentAdapter("محاسبة بقالتي"),
                            new PrintAttributes.Builder()
                                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                    .build());
                } catch (RuntimeException exception) {
                    Toast.makeText(SourceDocumentActivity.this,
                            "تعذرت تهيئة الطباعة: " + exception.getMessage(),
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        printWebView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (printWebView != null) {
            printWebView.stopLoading();
            printWebView.destroy();
            printWebView = null;
        }
        databaseExecutor.execute(() -> {
            if (database != null) {
                try { database.close(); } finally { database = null; }
            }
        });
        databaseExecutor.shutdown();
        super.onDestroy();
    }
}
