package com.esmaeil.groceryapp;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PartnerStatementActivity extends AppCompatActivity {
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private AppDatabase database;
    private volatile boolean destroyed;
    private final List<BusinessPartner> partners = new ArrayList<>();
    private Spinner partnerPicker;
    private TextView statementText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            finish();
            return;
        }
        buildScreen();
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
                List<BusinessPartner> customers = database.erpDao().getCustomers();
                List<BusinessPartner> suppliers = database.erpDao().getSuppliers();
                ArrayList<BusinessPartner> all = new ArrayList<>(customers);
                all.addAll(suppliers);
                String requestedPartnerId = getIntent().getStringExtra("partnerId");
                int selectedIndex = -1;
                if (requestedPartnerId != null) {
                    for (int i = 0; i < all.size(); i++) {
                        if (requestedPartnerId.equals(all.get(i).partnerId)) {
                            selectedIndex = i;
                            break;
                        }
                    }
                }
                final int initialSelection = selectedIndex;
                if (!destroyed) runOnUiThread(() -> {
                    if (destroyed || isFinishing() || isDestroyed()) return;
                    showPartners(all);
                    if (initialSelection >= 0) partnerPicker.setSelection(initialSelection);
                });
            } catch (RuntimeException exception) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) runOnUiThread(() -> {
                    if (destroyed || isFinishing() || isDestroyed()) return;
                    showMessage("تعذر فتح كشوف الحساب: " + safeMessage(exception));
                    finish();
                });
            }
        });
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.ui_background));
        scroll.setLayoutDirection(ViewGroup.LAYOUT_DIRECTION_RTL);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(ViewGroup.LAYOUT_DIRECTION_RTL);
        int padding = (int) (18 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);

        TextView title = new TextView(this);
        title.setText("كشف حساب العميل أو المورد");
        title.setTextSize(22);
        title.setTextColor(getColor(R.color.ui_primary_dark));
        title.setPadding(0, 0, 0, padding / 2);
        content.addView(title);

        partnerPicker = new Spinner(this);
        content.addView(partnerPicker, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statementText = new TextView(this);
        statementText.setTextSize(16);
        statementText.setText("جارٍ تحميل الحسابات...");
        statementText.setPadding(padding, padding, padding, padding);
        statementText.setTextColor(getColor(R.color.ui_text_primary));
        statementText.setBackgroundResource(R.drawable.bg_ui_card);
        statementText.setPadding(0, padding, 0, padding);
        content.addView(statementText);

        scroll.addView(content);
        setContentView(scroll);
    }

    private void showPartners(List<BusinessPartner> loaded) {
        partners.clear();
        partners.addAll(loaded);
        ArrayList<String> labels = new ArrayList<>();
        for (BusinessPartner partner : partners) {
            labels.add(partner.name + (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                    ? " — عميل" : " — مورد"));
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        partnerPicker.setAdapter(adapter);
        partnerPicker.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent,
                                       android.view.View view, int position, long id) {
                if (position >= 0 && position < partners.size()) {
                    loadStatement(partners.get(position));
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
                statementText.setText("اختر عميلاً أو مورداً لعرض حركات حسابه.");
            }
        });
        if (partners.isEmpty()) {
            statementText.setText("لا يوجد عملاء أو موردون نشطون لعرض كشوف حساباتهم.");
        }
    }

    private String displayReference(String referenceId) {
        if (referenceId == null) return "—";
        String invoiceNumber = InvoiceNumberService.getNumber(database, referenceId);
        return invoiceNumber == null ? referenceId : invoiceNumber + " (" + referenceId + ")";
    }

    private void loadStatement(BusinessPartner partner) {
        statementText.setText("جارٍ قراءة الحركات المرحلة من دفتر الأستاذ...");
        databaseExecutor.execute(() -> {
            try {
                if (destroyed || database == null) return;
                SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                List<PartnerStatementRow> rows =
                        database.erpDao().getPartnerStatementRows(partner.partnerId);
                StringBuilder output = new StringBuilder();
                output.append("الاسم: ").append(partner.name).append('\n');
                output.append("النوع: ").append(BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                        ? "عميل" : "مورد").append("\n");
                Map<String, Long> postedBalances =
                        new PartnerBalanceService(database).getPostedBalances(partner.partnerId);
                output.append("الرصيد الحالي من القيود المرحلة فقط (isPosted=1):\n");
                for (String currency : new String[]{MoneyCurrency.YER, MoneyCurrency.SAR}) {
                    long balance = postedBalances.get(currency);
                    output.append(currency).append(": ").append(FinancialMath.absoluteForDisplay(balance)).append(" — ")
                            .append(PartnerBalanceService.balanceLabel(partner.type, balance))
                            .append('\n');
                }
                output.append('\n');
                if (rows.isEmpty()) {
                    output.append("لا توجد حركات محاسبية مرحلة لهذا الحساب.");
                } else {
                    Map<String, Long> balances = new HashMap<>();
                    for (PartnerStatementRow row : rows) {
                        long movement = PartnerBalanceService.balanceMovement(partner.type, row.debit, row.credit);
                        long balance = FinancialMath.add(
                                balances.containsKey(row.currencyCode)
                                        ? balances.get(row.currencyCode) : 0L, movement);
                        balances.put(row.currencyCode, balance);
                        output.append(row.date).append('\n')
                                .append(row.description == null ? "حركة محاسبية" : row.description)
                                .append('\n')
                                .append("المرجع: ")
                                .append(row.referenceType == null ? "غير محدد" : row.referenceType)
                                .append(" / ")
                                .append(displayReference(row.referenceId))
                                .append('\n')
                                .append("مدين: ").append(row.debit).append(" | دائن: ")
                                .append(row.credit).append(" ").append(row.currencyCode)
                                .append('\n')
                                .append(balance >= 0 ? "الرصيد عليه/له: " : "الرصيد له/عليه: ")
                                .append(FinancialMath.absoluteForDisplay(balance)).append(" ").append(row.currencyCode)
                                .append(balance >= 0
                                        ? (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                                ? " — عليه" : " — له")
                                        : (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                                ? " — له" : " — عليه"))
                                .append("\n\n");
                    }
                    output.append("الرصيد الختامي حسب العملة:\n");
                    for (Map.Entry<String, Long> balance : balances.entrySet()) {
                        long amount = balance.getValue();
                        output.append(balance.getKey()).append(": ")
                                .append(FinancialMath.absoluteForDisplay(amount)).append(amount >= 0
                                        ? (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                                ? " عليه" : " له")
                                        : (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                                ? " له" : " عليه"))
                                .append('\n');
                    }
                }
                String result = output.toString();
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) statementText.setText(result);
                });
            } catch (RuntimeException exception) {
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed()) {
                        statementText.setText("تعذر قراءة كشف الحساب: " + safeMessage(exception));
                    }
                });
            }
        });
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty()
                ? "حدث خطأ غير محدد" : message;
    }

    private void showMessage(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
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
