package com.esmaeil.groceryapp;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AccountingOperationsActivity extends AppCompatActivity {
    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private final Object databaseLock = new Object();
    private AppDatabase database;
    private String selectedPartnerId;
    private boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            finish();
            return;
        }
        setContentView(R.layout.activity_accounting_operations);
        selectedPartnerId = getIntent().getStringExtra("partnerId");
        boolean openPayment = getIntent().getBooleanExtra("openPayment", false);
        boolean receipt = BusinessPartner.TYPE_CUSTOMER.equals(
                getIntent().getStringExtra("partnerType"));

        databaseExecutor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                AppUser activeUser = SessionManager.currentUser(opened);
                if (activeUser == null) {
                    opened.close();
                    runOnUiThread(this::finish);
                    return;
                }
                synchronized (databaseLock) {
                    if (destroyed) {
                        opened.close();
                        return;
                    }
                    database = opened;
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || database == null) return;
                    configureRoleBasedActions(activeUser);
                    bindOperationActions();
                    if (openPayment) {
                        findViewById(R.id.btnReceiveCustomer).post(
                                () -> showInvoicePicker(receipt));
                    }
                });
            } catch (RuntimeException exception) {
                if (opened != null) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this,
                                "تعذر فتح قاعدة البيانات المحلية؛ لم تُحذف أي بيانات",
                                Toast.LENGTH_LONG).show();
                        finish();
                    }
                });
            }
        });
    }

    private void configureRoleBasedActions(AppUser user) {
        String role = user.role;
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.POST_PURCHASE),
                R.id.btnPostPurchase);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.MANAGE_ACCOUNTING)
                        || SessionManager.isAllowed(role, SessionManager.Permission.MANAGE_PARTNERS),
                R.id.btnOpeningBalances);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.RECEIVE_PAYMENT),
                R.id.btnReceiveCustomer, R.id.btnSettleCreditInvoiceCash);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.PAY_SUPPLIER),
                R.id.btnPaySupplier);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.POST_EXPENSE),
                R.id.btnPostExpense);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.POST_RETURN),
                R.id.btnPostReturn);
        setActionVisibility(SessionManager.isAllowed(role, SessionManager.Permission.POST_WITHDRAWAL),
                R.id.btnOwnerWithdrawal);
        setActionVisibility(SessionManager.isAllowed(role,
                        SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT),
                R.id.btnSettlementDiscountAdmin);
        setActionVisibility(SessionManager.isAllowed(role,
                        SessionManager.Permission.MANAGE_PARTNERS),
                R.id.btnCustomerCreditLimits);
        setActionVisibility(SessionManager.isAllowed(role,
                        SessionManager.Permission.REVIEW_POSTING_CORRECTIONS),
                R.id.btnPostingCorrectionReview);
    }

    private void setActionVisibility(boolean visible, int... viewIds) {
        for (int viewId : viewIds) {
            android.view.View view = findViewById(viewId);
            if (view != null) view.setVisibility(visible ? android.view.View.VISIBLE
                    : android.view.View.GONE);
        }
    }

    private void bindOperationActions() {
        findViewById(R.id.btnPostPurchase).setOnClickListener(v -> showPurchaseForm());
        findViewById(R.id.btnReceiveCustomer).setOnClickListener(v -> showInvoicePicker(true));
        findViewById(R.id.btnPaySupplier).setOnClickListener(v -> showInvoicePicker(false));
        findViewById(R.id.btnPostExpense).setOnClickListener(v -> showExpenseForm());
        findViewById(R.id.btnPostReturn).setOnClickListener(v -> showReturnTypePicker());
        findViewById(R.id.btnOwnerWithdrawal).setOnClickListener(v -> showWithdrawalTypePicker());
        findViewById(R.id.btnOpeningBalances).setOnClickListener(v -> showOpeningBalanceForm());
        findViewById(R.id.btnOperationsDone).setOnClickListener(v -> finish());
        findViewById(R.id.btnSettlementDiscountAdmin)
                .setOnClickListener(v -> showSettlementDiscountAdmin());
        findViewById(R.id.btnCustomerCreditLimits)
                .setOnClickListener(v -> showCustomerCreditLimitDialog());
        findViewById(R.id.btnPostingCorrectionReview)
                .setOnClickListener(v -> showPostingCorrectionSearch());
        findViewById(R.id.btnSettleCreditInvoiceCash)
                .setOnClickListener(v -> showCreditInvoiceCashSettlementPicker());
    }

    @Override
    protected void onDestroy() {
        synchronized (databaseLock) {
            destroyed = true;
            if (database != null) {
                AppDatabase databaseToClose = database;
                database = null;
                databaseExecutor.execute(databaseToClose::close);
            }
        }
        databaseExecutor.shutdown();
        super.onDestroy();
    }


    /**
     * Read-only review screen. No posting is reversed from this screen yet;
     * it identifies the exact source document and shows its linked accounting context.
     */
    private void showPostingCorrectionSearch() {
        EditText queryInput = new EditText(this);
        queryInput.setSingleLine(true);
        queryInput.setHint("رقم الفاتورة أو رقم الحساب أو اسم العميل/المورد");
        queryInput.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this)
                 .setTitle("مراجعة الترحيلات — نطاق محدود")
                .setMessage("يمكن البحث برقم المستند أو رقم حساب الشريك أو اسمه. التنفيذ محصور حالياً في مرتجعات البيع والشراء المرحلة المؤهلة وبصلاحية المالك/المدير فقط. فواتير البيع والشراء العادية والدفعات والسندات والتسويات والأرصدة الافتتاحية وأرصدة الشركاء مقفلة؛ هذه الشاشة للمراجعة ولا تنفذ عكساً.")
                .setView(queryInput)
                .setNegativeButton("إغلاق", null)
                .setPositiveButton("بحث", (dialog, which) ->
                        loadPostingCorrectionCandidates(queryInput.getText().toString()))
                .show();
    }

    private void loadPostingCorrectionCandidates(String query) {
        databaseExecutor.execute(() -> {
            try {
                List<PostingCorrectionCandidate> candidates =
                        new PostingCorrectionService(database).search(query);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (candidates.isEmpty()) {
                        showMessage("لا توجد مستندات مطابقة لعبارة البحث");
                        return;
                    }
                    String[] labels = new String[candidates.size()];
                    for (int i = 0; i < candidates.size(); i++) {
                        PostingCorrectionCandidate item = candidates.get(i);
                        labels[i] = item.documentNumber + " | " + correctionTypeLabel(item.documentType)
                                + " | " + item.partnerName + " | " + item.total + " " + item.currencyCode;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("المستندات المطابقة — اختر للمراجعة")
                            .setItems(labels, (listDialog, selected) ->
                                    showPostingCorrectionCandidate(candidates.get(selected)))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                runOnUiThread(() -> showError("تعذر البحث عن الترحيلات", exception));
            }
        });
    }

    private void showPostingCorrectionCandidate(PostingCorrectionCandidate item) {
        String details = "رقم المستند: " + item.documentNumber
                + "\\nالنوع: " + correctionTypeLabel(item.documentType)
                + "\\nالشريك: " + item.partnerName
                + "\\nمعرّف الحساب: " + (item.partnerId == null ? "غير مرتبط" : item.partnerId)
                + "\\nالعملة: " + item.currencyCode
                + "\\nالإجمالي: " + item.total
                + "\\nالمدفوع: " + item.paid
                + "\\nالمرتجع: " + item.returnedAmount
                + "\\nالحالة: " + item.status
                + "\\nمرجع القيد: " + (item.journalEntryId == null ? "لا يوجد" : item.journalEntryId)
                + "\\n\nلم يتم عكس هذا المستند أو تغيير أي رصيد. يلزم فحص ارتباطاته قبل تفعيل التصحيح.";
        new AlertDialog.Builder(this)
                .setTitle("مراجعة المستند " + item.documentNumber)
                .setMessage(details)
                .setPositiveButton("حسناً", null)
                .show();
    }

    private String correctionTypeLabel(String type) {
        if ("SALE_CASH".equals(type)) return "بيع نقدي";
        if ("SALE_CREDIT".equals(type)) return "بيع آجل";
        if ("PURCHASE".equals(type)) return "شراء";
        if ("SALE_RETURN".equals(type)) return "مرتجع بيع";
        if ("PURCHASE_RETURN".equals(type)) return "مرتجع شراء";
        if (OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(type)) return "رصيد عميل افتتاحي";
        if (OpeningBalanceService.SUPPLIER_PAYABLE.equals(type)) return "رصيد مورد افتتاحي";
        return type == null ? "غير معروف" : type;
    }

    private void showCustomerCreditLimitDialog() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
                List<BusinessPartner> customers = database.erpDao().getCustomers();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || database == null) return;
                    if (customers.isEmpty()) {
                        Toast.makeText(this, "لا يوجد عملاء نشطون", Toast.LENGTH_LONG).show();
                        return;
                    }
                    LinearLayout form = new LinearLayout(this);
                    form.setOrientation(LinearLayout.VERTICAL);
                    form.setPadding(28, 12, 28, 4);
                    Spinner customerPicker = new Spinner(this);
                    ArrayList<String> customerNames = new ArrayList<>();
                    for (BusinessPartner customer : customers) customerNames.add(customer.name);
                    customerPicker.setAdapter(new ArrayAdapter<>(this,
                            android.R.layout.simple_spinner_dropdown_item, customerNames));
                    form.addView(customerPicker);
                    Spinner currencyPicker = new Spinner(this);
                    currencyPicker.setAdapter(new ArrayAdapter<>(this,
                            android.R.layout.simple_spinner_dropdown_item,
                            new String[]{"YER", "SAR"}));
                    form.addView(currencyPicker);
                    EditText limitInput = new EditText(this);
                    limitInput.setSingleLine(true);
                    limitInput.setInputType(InputType.TYPE_CLASS_NUMBER);
                    limitInput.setHint("حد الائتمان بالعملة المختارة (0 لمنع الآجل)");
                    form.addView(limitInput);
                    new AlertDialog.Builder(this)
                            .setTitle("تحديد حد ائتمان العميل")
                            .setMessage("اترك الحقل دون قيمة لإلغاء الإعداد والعودة إلى حد غير محدود.")
                            .setView(form)
                            .setNegativeButton("إلغاء", null)
                            .setNeutralButton("حفظ الحد", (dialog, which) -> {
                                int selected = customerPicker.getSelectedItemPosition();
                                if (selected < 0 || selected >= customers.size()) return;
                                String currency = String.valueOf(currencyPicker.getSelectedItem());
                                String raw = limitInput.getText().toString().trim();
                                databaseExecutor.execute(() -> {
                                    try {
                                        SessionManager.require(database,
                                                SessionManager.Permission.MANAGE_PARTNERS);
                                        if (raw.isEmpty()) {
                                            new CustomerCreditLimitService(database).clearLimit(
                                                    customers.get(selected).partnerId, currency);
                                        } else {
                                            long limit = Long.parseLong(raw);
                                            new CustomerCreditLimitService(database).setLimit(
                                                    customers.get(selected).partnerId, currency, limit);
                                        }
                                        runOnUiThread(() -> Toast.makeText(this,
                                                "تم تحديث حد الائتمان", Toast.LENGTH_LONG).show());
                                    } catch (RuntimeException exception) {
                                        runOnUiThread(() -> Toast.makeText(this,
                                                "تعذر تحديث الحد: " + exception.getMessage(),
                                                Toast.LENGTH_LONG).show());
                                    }
                                });
                            }).show();
                });
            } catch (RuntimeException exception) {
                runOnUiThread(() -> Toast.makeText(this,
                        "تعذر تحميل العملاء: " + exception.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showSettlementDiscountAdmin() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database,
                        SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT);
                boolean enabled = "true".equals(database.erpDao()
                        .getSetting("settlement_discount_enabled"));
                List<AppUser> eligible = new ArrayList<>();
                for (AppUser user : database.erpDao().getActiveAppUsers()) {
                    if (AppUser.ROLE_ACCOUNTANT.equals(user.role)
                            || AppUser.ROLE_CASHIER.equals(user.role)) {
                        eligible.add(user);
                    }
                }
                runOnUiThread(() -> {
                    String policyLabel = enabled
                            ? "إيقاف سياسة خصم التسوية 2.5%"
                            : "تفعيل سياسة خصم التسوية 2.5%";
                    String[] actions = new String[]{policyLabel,
                            "إدارة صلاحية المحاسب أو أمين الصندوق"};
                    new AlertDialog.Builder(this)
                            .setTitle("إدارة خصم تسوية العملاء")
                            .setItems(actions, (dialog, which) -> {
                                if (which == 0) {
                                    setSettlementDiscountPolicy(!enabled);
                                } else {
                                    showSettlementDiscountUsers(eligible);
                                }
                            })
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("لا يمكن إدارة خصم التسوية", exception);
            }
        });
    }

    private void setSettlementDiscountPolicy(boolean enabled) {
        databaseExecutor.execute(() -> {
            try {
                new PaymentService(database).setSettlementDiscountEnabled(enabled);
                runOnUiThread(() -> showMessage(enabled
                        ? "تم تفعيل سياسة خصم التسوية 2.5%"
                        : "تم إيقاف سياسة خصم التسوية 2.5%"));
            } catch (RuntimeException exception) {
                showError("تعذر تحديث سياسة الخصم", exception);
            }
        });
    }

    private void showSettlementDiscountUsers(List<AppUser> users) {
        if (users.isEmpty()) {
            showMessage("لا يوجد محاسب أو أمين صندوق نشط لمنحه الصلاحية");
            return;
        }
        databaseExecutor.execute(() -> {
            boolean[] granted = new boolean[users.size()];
            String[] labels = new String[users.size()];
            for (int i = 0; i < users.size(); i++) {
                AppUser user = users.get(i);
                granted[i] = "true".equals(database.erpDao().getSetting(
                        "permission:SETTLEMENT_DISCOUNT:" + user.userId));
                labels[i] = user.username + " — "
                        + (AppUser.ROLE_ACCOUNTANT.equals(user.role) ? "محاسب" : "أمين صندوق")
                        + (granted[i] ? " — الصلاحية ممنوحة (اضغط للسحب)"
                        : " — الصلاحية غير ممنوحة (اضغط للمنح)");
            }
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("منح أو سحب صلاحية خصم التسوية")
                    .setItems(labels, (dialog, which) -> {
                        AppUser target = users.get(which);
                        databaseExecutor.execute(() -> {
                            try {
                                new PaymentService(database).setSettlementDiscountPermission(
                                        target.userId, !granted[which]);
                                runOnUiThread(() -> showMessage(!granted[which]
                                        ? "مُنحت صلاحية خصم التسوية للمستخدم " + target.username
                                        : "سُحبت صلاحية خصم التسوية من المستخدم " + target.username));
                            } catch (RuntimeException exception) {
                                showError("تعذر تغيير صلاحية المستخدم", exception);
                            }
                        });
                    })
                    .setNegativeButton("إغلاق", null)
                    .show());
        });
    }

    private void showPurchaseForm() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.POST_PURCHASE);
                List<BusinessPartner> suppliers = database.erpDao().getSuppliers();
                List<InventoryItem> items = database.inventoryDao().getAllItems();
                runOnUiThread(() -> {
                    if (suppliers.isEmpty()) {
                        showMessage("أضف موردًا من شاشة العملاء والموردين أولًا");
                    } else if (items.isEmpty()) {
                        showMessage("أضف صنفًا نشطًا إلى المخزون أولًا");
                    } else {
                        showPurchaseForm(suppliers, items);
                    }
                });
            } catch (RuntimeException exception) {
                showError("تعذر بدء فاتورة الشراء", exception);
            }
        });
    }

    private void showPurchaseForm(List<BusinessPartner> suppliers, List<InventoryItem> items) {
        LinearLayout form = createForm();
        Spinner supplier = spinner(form, Arrays.asList(partnerNames(suppliers)));
        Spinner currency = spinner(form, MoneyCurrency.all());
        TextView linesSummary = new TextView(this);
        linesSummary.setText("لم تُضف أصناف بعد");
        form.addView(linesSummary);
        ArrayList<PurchaseService.PurchaseLine> lines = new ArrayList<>();
        ArrayList<String> lineNames = new ArrayList<>();
        Button addLine = new Button(this);
        addLine.setText("إضافة صنف للفاتورة");
        form.addView(addLine);
        EditText directCosts = addField(form, "النقل والمصاريف المباشرة (أصغر وحدة نقدية)", true);
        EditText paid = addField(form, "المبلغ المدفوع الآن (0 للشراء الآجل)", true);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("فاتورة شراء متعددة الأصناف")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل الشراء", null)
                .create();
        addLine.setOnClickListener(v -> {
            String code = currency.getSelectedItem().toString();
            ArrayList<InventoryItem> eligible = new ArrayList<>();
            for (InventoryItem item : items) {
                if (code.equals(item.currencyCode)) {
                    eligible.add(item);
                }
            }
            if (eligible.isEmpty()) {
                showMessage("لا توجد أصناف نشطة بهذه العملة");
                return;
            }
            String[] labels = new String[eligible.size()];
            for (int i = 0; i < eligible.size(); i++) {
                InventoryItem item = eligible.get(i);
                labels[i] = item.itemName + " — المخزون: " + item.quantity;
            }
            new AlertDialog.Builder(this)
                    .setTitle("اختر الصنف")
                    .setItems(labels, (choiceDialog, index) ->
                            showPurchaseLineForm(eligible.get(index), lines, lineNames,
                                    linesSummary, currency))
                    .setNegativeButton("إلغاء", null)
                    .show();
        });
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    if (lines.isEmpty()) {
                        showMessage("أضف صنفًا واحدًا على الأقل");
                        return;
                    }
                    long costs;
                    long amountPaid;
                    try {
                        costs = parseNonNegative(directCosts.getText().toString());
                        amountPaid = parseNonNegative(paid.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    String supplierId = suppliers.get(supplier.getSelectedItemPosition()).partnerId;
                    String currencyCode = currency.getSelectedItem().toString();
                    String fingerprint = purchaseFingerprint(
                            supplierId, currencyCode, lines, costs, amountPaid);
                    String operationKey;
                    try {
                        operationKey = pendingKey("purchase", fingerprint);
                    } catch (RuntimeException exception) {
                        showError("تعذر حفظ مفتاح منع التكرار", exception);
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            Invoice invoice = new PurchaseService(database).postPurchase(
                                    supplierId, new ArrayList<>(lines), costs, amountPaid,
                                    currencyCode, operationKey);
                            boolean keyCleared = clearPendingKey("purchase", operationKey);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("رُحّلت فاتورة الشراء " + invoice.invoiceId
                                        + " إلى Room" + pendingKeyWarning(keyCleared));
                            });
                        } catch (RuntimeException exception) {
                            showError("لم تُرحّل فاتورة الشراء", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showPurchaseLineForm(InventoryItem item,
                                      List<PurchaseService.PurchaseLine> lines,
                                      List<String> lineNames, TextView summary,
                                      Spinner currency) {
        databaseExecutor.execute(() -> {
            try {
                List<UnitConversion> conversions = database.inventoryDao()
                        .getActiveUnitConversions(item.itemId);
                ArrayList<String> unitLabels = new ArrayList<>();
                ArrayList<String> unitIds = new ArrayList<>();
                unitLabels.add(database.inventoryDao().getUnitName(item.baseUnitId) == null
                        ? "الوحدة الأساسية"
                        : database.inventoryDao().getUnitName(item.baseUnitId) + " (أساسية)");
                unitIds.add(null);
                for (UnitConversion conversion : conversions) {
                    String unitName = database.inventoryDao().getUnitName(conversion.unitId);
                    if (unitName != null && conversion.baseUnitsPerUnitScaled > 0) {
                        unitLabels.add(unitName + " — كل وحدة = "
                                + QuantityMath.fromScaled(conversion.baseUnitsPerUnitScaled)
                                .stripTrailingZeros().toPlainString() + " "
                                + (database.inventoryDao().getUnitName(item.baseUnitId) == null
                                        ? "أساسية" : database.inventoryDao().getUnitName(item.baseUnitId)));
                        unitIds.add(conversion.unitId);
                    }
                }
                runOnUiThread(() -> {
                    LinearLayout form = createForm();
                    Spinner unit = spinner(form, unitLabels);
                    EditText quantity = new EditText(this);
                    quantity.setHint("الكمية بالوحدة المختارة (يدعم الكسور)");
                    quantity.setInputType(InputType.TYPE_CLASS_NUMBER
                            | InputType.TYPE_NUMBER_FLAG_DECIMAL
                            | InputType.TYPE_NUMBER_FLAG_SIGNED);
                    form.addView(quantity);
                    EditText unitPrice = addField(form,
                            "سعر الشراء للوحدة المختارة (أصغر وحدة نقدية)", true);
                    AlertDialog dialog = new AlertDialog.Builder(this)
                            .setTitle(item.itemName)
                            .setView(form)
                            .setNegativeButton("إلغاء", null)
                            .setPositiveButton("إضافة", null)
                            .create();
                    dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                            .setOnClickListener(v -> {
                                try {
                                    java.math.BigDecimal count = parsePositiveQuantity(
                                            quantity.getText().toString());
                                    long price = parsePositive(unitPrice.getText().toString());
                                    String selectedUnitId = unitIds.get(unit.getSelectedItemPosition());
                                    lines.add(new PurchaseService.PurchaseLine(
                                            item.itemId, count, selectedUnitId, price));
                                    lineNames.add(item.itemName + " × "
                                            + count.stripTrailingZeros().toPlainString() + " "
                                            + unit.getSelectedItem() + " — " + price);
                                    StringBuilder text = new StringBuilder();
                                    for (String line : lineNames) {
                                        text.append(line).append('\n');
                                    }
                                    summary.setText(text.toString());
                                    currency.setEnabled(false);
                                    dialog.dismiss();
                                } catch (IllegalArgumentException exception) {
                                    showMessage(exception.getMessage());
                                }
                            }));
                    dialog.show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر تحميل وحدات الصنف", exception);
            }
        });
    }

    private void showCreditInvoiceCashSettlementPicker() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.RECEIVE_PAYMENT);
                List<Invoice> invoices = database.erpDao()
                        .getOutstandingInvoicesByTypes(Arrays.asList("SALE_CREDIT"));
                ArrayList<Invoice> eligible = new ArrayList<>();
                for (Invoice invoice : invoices) {
                    if ((selectedPartnerId == null || selectedPartnerId.equals(invoice.partnerId))
                            && invoice.partnerId != null
                            && invoice.total > invoice.paid + invoice.returnedAmount) {
                        eligible.add(invoice);
                    }
                }
                String[] labels = new String[eligible.size()];
                for (int i = 0; i < eligible.size(); i++) {
                    Invoice invoice = eligible.get(i);
                    BusinessPartner partner = database.erpDao().getPartner(invoice.partnerId);
                    String partnerName = partner == null ? "عميل غير معروف" : partner.name;
                    labels[i] = partnerName + " — المتبقي "
                            + (invoice.total - invoice.paid - invoice.returnedAmount)
                            + " " + (MoneyCurrency.YER.equals(invoice.currencyCode)
                                    ? "ريال يمني" : "ريال سعودي")
                            + " — " + invoice.invoiceId.substring(0,
                                    Math.min(8, invoice.invoiceId.length()));
                }
                runOnUiThread(() -> {
                    if (eligible.isEmpty()) {
                        showMessage("لا توجد فواتير بيع آجلة مستحقة للتسوية النقدية");
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("تسوية فاتورة آجلة نقداً")
                            .setItems(labels, (dialog, which) ->
                                    showCreditInvoiceCashSettlementReason(eligible.get(which)))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر تحميل الفواتير الآجلة", exception);
            }
        });
    }

    private void showCreditInvoiceCashSettlementReason(Invoice invoice) {
        EditText reason = new EditText(this);
        reason.setHint("سبب التسوية النقدية (إلزامي)");
        reason.setMinLines(2);
        reason.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        long outstanding = invoice.total - invoice.paid - invoice.returnedAmount;
        new AlertDialog.Builder(this)
                .setTitle("تأكيد تسوية الفاتورة")
                .setMessage("سيُحصّل كامل المتبقي " + outstanding + " "
                        + (MoneyCurrency.YER.equals(invoice.currencyCode)
                                ? "ريال يمني" : "ريال سعودي")
                        + "، مع إبقاء الفاتورة الأصلية وحركة المخزون والتكلفة كما هي.")
                .setView(reason)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل سند القبض", (dialog, which) -> {
                    String note = reason.getText().toString().trim();
                    if (note.isEmpty()) {
                        showMessage("سبب التسوية مطلوب");
                        return;
                    }
                    databaseExecutor.execute(() -> {
                        try {
                            Payment payment = new PaymentService(database)
                                    .settleCreditInvoiceAsCash(invoice.invoiceId, note,
                                            "CREDIT_CASH_SETTLEMENT:" + invoice.invoiceId);
                            AppUser documentViewer = SessionManager.currentUser(database);
                            boolean canOpenVoucherDocument = documentViewer != null
                                    && SessionManager.isAllowed(documentViewer.role,
                                            SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                            String successMessage = "تم تحصيل الفاتورة نقداً وترحيل السند "
                                    + payment.paymentId;
                            runOnUiThread(() -> {
                                if (canOpenVoucherDocument) {
                                    new AlertDialog.Builder(this)
                                            .setTitle("تم تحصيل الفاتورة نقداً")
                                            .setMessage(successMessage)
                                            .setPositiveButton("عرض سند القبض / الطباعة", (d, w) ->
                                                    startActivity(new Intent(this, SourceDocumentActivity.class)
                                                            .putExtra("sourceType", "RECEIPT")
                                                            .putExtra("sourceId", payment.paymentId)))
                                            .setNegativeButton("إغلاق", null)
                                            .show();
                                } else {
                                    showMessage(successMessage);
                                }
                            });
                        } catch (RuntimeException exception) {
                            showError("تعذر تسوية الفاتورة نقداً", exception);
                        }
                    });
                })
                .show();
    }

    private void showInvoicePicker(boolean receipt) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, receipt
                        ? SessionManager.Permission.RECEIVE_PAYMENT
                        : SessionManager.Permission.PAY_SUPPLIER);
                List<Invoice> invoices = database.erpDao().getOutstandingInvoicesByTypes(receipt
                        ? Arrays.asList("SALE_CASH", "SALE_CREDIT",
                                OpeningBalanceService.CUSTOMER_RECEIVABLE)
                        : Arrays.asList("PURCHASE", OpeningBalanceService.SUPPLIER_PAYABLE));
                ArrayList<Invoice> outstanding = new ArrayList<>();
                for (Invoice invoice : invoices) {
                    boolean partnerMatches = selectedPartnerId == null
                            || selectedPartnerId.equals(invoice.partnerId);
                    if (partnerMatches
                            && invoice.total > invoice.paid + invoice.returnedAmount) {
                        outstanding.add(invoice);
                    }
                }
                runOnUiThread(() -> {
                    if (outstanding.isEmpty()) {
                        showMessage(receipt ? "لا توجد ذمم عملاء مستحقة للتحصيل"
                                : "لا توجد ذمم موردين مستحقة للسداد");
                        return;
                    }
                    String[] labels = new String[outstanding.size()];
                    for (int i = 0; i < outstanding.size(); i++) {
                        Invoice invoice = outstanding.get(i);
                        labels[i] = invoice.type + " — متبقي "
                                + (invoice.total - invoice.paid - invoice.returnedAmount)
                                + " " + invoice.currencyCode + " — "
                                + invoice.invoiceId.substring(0, 8);
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(receipt ? "اختر فاتورة العميل" : "اختر فاتورة المورد")
                            .setItems(labels, (dialog, which) ->
                                    showPaymentAmount(outstanding.get(which), receipt))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر قراءة الفواتير المستحقة", exception);
            }
        });
    }

    private void showPaymentAmount(Invoice invoice, boolean receipt) {
        long due = invoice.total - invoice.paid - invoice.returnedAmount;
        EditText amount = new EditText(this);
        amount.setHint("المبلغ (الحد الأقصى " + due + " " + invoice.currencyCode + ")");
        amount.setInputType(InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(receipt ? "سند قبض" : "سند سداد")
                .setView(amount)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("متابعة", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    long value;
                    try {
                        value = parsePositive(amount.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    Button continueButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    continueButton.setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            long discount = receipt
                                    ? new PaymentService(database).previewCustomerSettlementDiscount(
                                            invoice.invoiceId, value) : 0;
                            runOnUiThread(() -> {
                                if (discount > 0) {
                                    continueButton.setEnabled(true);
                                    new AlertDialog.Builder(this)
                                            .setTitle("معاينة خصم التسوية")
                                            .setMessage("الرصيد المستحق: " + due + " "
                                                    + invoice.currencyCode
                                                    + "\\nخصم التسوية 2.5%: " + discount + " "
                                                    + invoice.currencyCode
                                                    + "\\nالمبلغ المقبوض: " + value + " "
                                                    + invoice.currencyCode
                                                    + "\\nسيُغلق رصيد العميل بالكامل بقيد مرحّل متوازن.")
                                            .setNegativeButton("مراجعة المبلغ", null)
                                            .setPositiveButton("تأكيد وترحيل", (d, which) ->
                                                    postPayment(invoice, receipt, value, dialog))
                                            .show();
                                } else {
                                    postPayment(invoice, receipt, value, dialog);
                                }
                            });
                        } catch (RuntimeException exception) {
                            runOnUiThread(() -> continueButton.setEnabled(true));
                            showError("تعذر معاينة خصم التسوية", exception);
                        }
                    });
                }));
        dialog.show();
    }

    private void postPayment(Invoice invoice, boolean receipt, long value, AlertDialog dialog) {
        String fingerprint = invoice.invoiceId + "|" + value + "|" + receipt;
        String operationKey;
        try {
            operationKey = pendingKey(receipt ? "receipt" : "supplier-payment", fingerprint);
        } catch (RuntimeException exception) {
            showError("تعذر حفظ مفتاح منع التكرار", exception);
            return;
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        databaseExecutor.execute(() -> {
            try {
                Payment payment = receipt
                        ? new PaymentService(database).postCustomerReceipt(
                                invoice.invoiceId, value, operationKey)
                        : new PaymentService(database).postSupplierPayment(
                                invoice.invoiceId, value, operationKey);
                boolean keyCleared = clearPendingKey(
                        receipt ? "receipt" : "supplier-payment", operationKey);
                AppUser documentViewer = SessionManager.currentUser(database);
                boolean canOpenVoucherDocument = documentViewer != null
                        && SessionManager.isAllowed(documentViewer.role,
                                SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                String successMessage = (receipt ? "تم ترحيل سند القبض " : "تم ترحيل سند السداد ")
                        + payment.paymentId + pendingKeyWarning(keyCleared)
                        + (payment.discount > 0 ? " — خصم التسوية: " + payment.discount
                        + " " + payment.currencyCode : "");
                runOnUiThread(() -> {
                    dialog.dismiss();
                    if (canOpenVoucherDocument) {
                        new AlertDialog.Builder(this)
                                .setTitle(receipt ? "تم ترحيل سند القبض" : "تم ترحيل سند السداد")
                                .setMessage(successMessage)
                                .setPositiveButton("عرض السند / الطباعة", (d, which) ->
                                        startActivity(new Intent(this, SourceDocumentActivity.class)
                                                .putExtra("sourceType", receipt ? "RECEIPT" : "SUPPLIER_PAYMENT")
                                                .putExtra("sourceId", payment.paymentId)))
                                .setNegativeButton("إغلاق", null)
                                .show();
                    } else {
                        showMessage(successMessage);
                    }
                });
            } catch (RuntimeException exception) {
                showError("لم يُرحّل السند", exception);
                runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setEnabled(true));
            }
        });
    }

    private void showExpenseForm() {
        LinearLayout form = createForm();
        EditText description = addField(form, "بيان المصروف", false);
        EditText amount = addField(form, "المبلغ (أصغر وحدة نقدية)", true);
        Spinner currency = spinner(form, MoneyCurrency.all());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("مصروف تشغيلي")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل المصروف", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = description.getText().toString().trim();
                    String code = currency.getSelectedItem().toString();
                    long value;
                    try {
                        value = parsePositive(amount.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    if (text.isEmpty()) {
                        showMessage("بيان المصروف مطلوب");
                        return;
                    }
                    String fingerprint = text + "|" + value + "|" + code;
                    String operationKey;
                    try {
                        operationKey = pendingKey("expense", fingerprint);
                    } catch (RuntimeException exception) {
                        showError("تعذر حفظ مفتاح منع التكرار", exception);
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            Expense expense = new ExpenseService(database).postExpense(
                                    text, value, code, operationKey);
                            boolean keyCleared = clearPendingKey("expense", operationKey);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("رُحّل المصروف " + expense.expenseId
                                        + pendingKeyWarning(keyCleared));
                            });
                        } catch (RuntimeException exception) {
                            showError("لم يُرحّل المصروف", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showOpeningBalanceForm() {
        new AlertDialog.Builder(this)
                .setTitle("نوع الرصيد الافتتاحي")
                .setItems(new String[]{"صندوق YER", "صندوق SAR", "ذمم عميل", "ذمم مورد"},
                        (dialog, which) -> {
                            if (which == 0 || which == 1) {
                                showOpeningCashForm(which == 0
                                        ? MoneyCurrency.YER : MoneyCurrency.SAR);
                            } else if (which == 2) {
                                showPartnerOpeningBalanceForm(
                                        OpeningBalanceService.CUSTOMER_RECEIVABLE);
                            } else {
                                showPartnerOpeningBalanceForm(
                                        OpeningBalanceService.SUPPLIER_PAYABLE);
                            }
                        })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showOpeningCashForm(String currencyCode) {
        EditText amount = new EditText(this);
        amount.setHint("المبلغ الافتتاحي " + currencyCode);
        amount.setInputType(InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("رصيد صندوق افتتاحي")
                .setView(amount)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    long value;
                    try {
                        value = parsePositive(amount.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    String fingerprint = currencyCode + "|" + value;
                    String operationKey = pendingKey("opening-cash", fingerprint);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            new CashOpeningService(database).postOpeningCash(
                                    value, currencyCode, operationKey);
                            runOnUiThread(() -> {
                                clearPendingKey("opening-cash", operationKey);
                                dialog.dismiss();
                                showMessage("تم ترحيل رصيد الصندوق الافتتاحي");
                            });
                        } catch (RuntimeException exception) {
                            showError("لم يُرحّل رصيد الصندوق الافتتاحي", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showPartnerOpeningBalanceForm(String balanceType) {
        String partnerType = OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(balanceType)
                ? BusinessPartner.TYPE_CUSTOMER : BusinessPartner.TYPE_SUPPLIER;
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
                List<BusinessPartner> partners = partnerType.equals(BusinessPartner.TYPE_CUSTOMER)
                        ? database.erpDao().getCustomers() : database.erpDao().getSuppliers();
                runOnUiThread(() -> {
                    if (partners.isEmpty()) {
                        showMessage(partnerType.equals(BusinessPartner.TYPE_CUSTOMER)
                                ? "أضف عميلًا أولًا" : "أضف موردًا أولًا");
                        return;
                    }
                    LinearLayout form = createForm();
                    ArrayList<String> labels = new ArrayList<>();
                    for (BusinessPartner partner : partners) {
                        labels.add(partner.name);
                    }
                    Spinner partner = spinner(form, labels);
                    Spinner currency = spinner(form, MoneyCurrency.all());
                    EditText amount = addField(form, "الرصيد الافتتاحي (أصغر وحدة نقدية)", true);
                    AlertDialog dialog = new AlertDialog.Builder(this)
                            .setTitle(partnerType.equals(BusinessPartner.TYPE_CUSTOMER)
                                    ? "ذمم عميل افتتاحية" : "ذمم مورد افتتاحية")
                            .setView(form)
                            .setNegativeButton("إلغاء", null)
                            .setPositiveButton("ترحيل", null)
                            .create();
                    dialog.setOnShowListener(ignored -> dialog
                            .getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                                long value;
                                try {
                                    value = parsePositive(amount.getText().toString());
                                } catch (IllegalArgumentException exception) {
                                    showMessage(exception.getMessage());
                                    return;
                                }
                                BusinessPartner selected = partners.get(
                                        partner.getSelectedItemPosition());
                                String code = currency.getSelectedItem().toString();
                                String fingerprint = selected.partnerId + "|" + balanceType
                                        + "|" + value + "|" + code;
                                String operationKey = pendingKey("opening-partner", fingerprint);
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                                databaseExecutor.execute(() -> {
                                    try {
                                        Invoice invoice = new OpeningBalanceService(database)
                                                .postPartnerBalance(selected.partnerId,
                                                        balanceType, value, code, operationKey);
                                        boolean cleared = clearPendingKey(
                                                "opening-partner", operationKey);
                                        runOnUiThread(() -> {
                                            dialog.dismiss();
                                            showMessage("تم ترحيل الرصيد الافتتاحي "
                                                    + invoice.invoiceId
                                                    + (cleared ? "" : "؛ حُفظ مفتاح منع التكرار"));
                                        });
                                    } catch (RuntimeException exception) {
                                        showError("لم يُرحّل رصيد الشريك الافتتاحي", exception);
                                        runOnUiThread(() -> dialog.getButton(
                                                AlertDialog.BUTTON_POSITIVE).setEnabled(true));
                                    }
                                });
                            }));
                    dialog.show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر تحميل الشركاء للأرصدة الافتتاحية", exception);
            }
        });
    }

    private void showReturnTypePicker() {
        new AlertDialog.Builder(this)
                .setTitle("نوع المرتجع")
                .setItems(new String[]{"مرتجع مبيعات", "مرتجع مشتريات"},
                        (dialog, which) -> showReturnInvoicePicker(which == 0))
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showReturnInvoicePicker(boolean saleReturn) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.POST_RETURN);
                List<Invoice> invoices = database.erpDao().getRecentInvoicesByTypes(saleReturn
                        ? Arrays.asList("SALE_CASH", "SALE_CREDIT")
                        : Arrays.asList("PURCHASE"));
                runOnUiThread(() -> {
                    if (invoices.isEmpty()) {
                        showMessage("لا توجد فواتير مناسبة للمرتجع");
                        return;
                    }
                    String[] labels = new String[invoices.size()];
                    for (int i = 0; i < invoices.size(); i++) {
                        Invoice invoice = invoices.get(i);
                        labels[i] = invoice.type + " — " + invoice.total + " "
                                + invoice.currencyCode + " — "
                                + invoice.invoiceId.substring(0, 8);
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("اختر الفاتورة الأصلية")
                            .setItems(labels, (dialog, which) ->
                                    showReturnLinePicker(invoices.get(which), saleReturn))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر قراءة الفواتير", exception);
            }
        });
    }

    private void showReturnLinePicker(Invoice invoice, boolean saleReturn) {
        databaseExecutor.execute(() -> {
            try {
                List<InvoiceLine> lines = database.erpDao().getInvoiceLines(invoice.invoiceId);
                ArrayList<InvoiceLine> returnable = new ArrayList<>();
                ArrayList<String> labels = new ArrayList<>();
                for (InvoiceLine line : lines) {
                    long originalBaseScaled = line.baseQuantityScaled > 0
                            ? line.baseQuantityScaled
                            : QuantityMath.toScaled(java.math.BigDecimal.valueOf(line.quantity));
                    long returnedScaled = database.erpDao().getReturnedQuantityScaled(line.lineId);
                    if (returnedScaled < originalBaseScaled) {
                        returnable.add(line);
                        InventoryItem item = database.inventoryDao().getItem(line.itemId);
                        String unit = item == null ? ""
                                : database.inventoryDao().getUnitName(item.baseUnitId);
                        long remainingScaled = originalBaseScaled - returnedScaled;
                        labels.add((item == null ? line.itemId : item.itemName)
                                + " — المتبقي للمرتجع: "
                                + QuantityMath.fromScaled(remainingScaled)
                                .stripTrailingZeros().toPlainString()
                                + (unit == null ? "" : " " + unit));
                    }
                }
                runOnUiThread(() -> {
                    if (returnable.isEmpty()) {
                        showMessage("تم إرجاع جميع كميات هذه الفاتورة");
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("اختر الصنف المرتجع")
                            .setItems(labels.toArray(new String[0]), (dialog, which) ->
                                    showReturnQuantity(invoice, returnable.get(which), saleReturn))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر قراءة أصناف الفاتورة", exception);
            }
        });
    }

    private void showReturnQuantity(Invoice invoice, InvoiceLine line, boolean saleReturn) {
        databaseExecutor.execute(() -> {
            try {
                InventoryItem item = database.inventoryDao().getItem(line.itemId);
                if (item == null) {
                    throw new IllegalStateException("الصنف الأصلي غير موجود");
                }
                long originalBaseScaled = line.baseQuantityScaled > 0
                        ? line.baseQuantityScaled
                        : QuantityMath.toScaled(java.math.BigDecimal.valueOf(line.quantity));
                long returnedScaled = database.erpDao().getReturnedQuantityScaled(line.lineId);
                long remainingScaled = Math.max(0L, originalBaseScaled - returnedScaled);
                List<UnitConversion> conversions = database.inventoryDao()
                        .getActiveUnitConversions(item.itemId);
                String baseUnitName = database.inventoryDao().getUnitName(item.baseUnitId);
                ArrayList<String> conversionNames = new ArrayList<>();
                for (UnitConversion conversion : conversions) {
                    conversionNames.add(database.inventoryDao().getUnitName(conversion.unitId));
                }
                runOnUiThread(() -> showReturnQuantity(invoice, line, saleReturn, item,
                        remainingScaled, conversions, baseUnitName, conversionNames));
            } catch (RuntimeException exception) {
                showError("تعذر قراءة الكمية المتبقية ووحدات الصنف", exception);
            }
        });
    }

    private void showReturnQuantity(Invoice invoice, InvoiceLine line, boolean saleReturn,
                                   InventoryItem item, long remainingScaled,
                                   List<UnitConversion> conversions, String baseName,
                                   List<String> conversionNames) {
        LinearLayout form = createForm();
        ArrayList<String> unitIds = new ArrayList<>();
        ArrayList<String> unitLabels = new ArrayList<>();
        unitIds.add(null);
        unitLabels.add((baseName == null ? "الوحدة الأساسية" : baseName) + " (أساسية)");
        for (int conversionIndex = 0; conversionIndex < conversions.size(); conversionIndex++) {
            UnitConversion conversion = conversions.get(conversionIndex);
            String name = conversionNames.get(conversionIndex);
            if (name != null && conversion.baseUnitsPerUnitScaled > 0) {
                unitIds.add(conversion.unitId);
                unitLabels.add(name + " — معامل " + QuantityMath.fromScaled(
                        conversion.baseUnitsPerUnitScaled).stripTrailingZeros().toPlainString());
            }
        }
        Spinner returnUnit = new Spinner(this);
        returnUnit.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, unitLabels));
        form.addView(returnUnit);
        TextView remainingLabel = new TextView(this);
        remainingLabel.setPadding(8, 8, 8, 8);
        form.addView(remainingLabel);
        EditText quantity = new EditText(this);
        quantity.setHint("الكمية المرتجعة");
        quantity.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        form.addView(quantity);
        Runnable updateRemaining = () -> {
            int selected = returnUnit.getSelectedItemPosition();
            long factorScaled = 1_000_000L;
            if (selected > 0) {
                String selectedId = unitIds.get(selected);
                for (UnitConversion conversion : conversions) {
                    if (selectedId.equals(conversion.unitId)) {
                        factorScaled = conversion.baseUnitsPerUnitScaled;
                        break;
                    }
                }
            }
            java.math.BigDecimal maxEntered = java.math.BigDecimal.valueOf(remainingScaled)
                    .divide(java.math.BigDecimal.valueOf(factorScaled), 6,
                            java.math.RoundingMode.DOWN);
            remainingLabel.setText("المتبقي: "
                    + QuantityMath.fromScaled(remainingScaled).stripTrailingZeros().toPlainString()
                    + " " + (baseName == null ? "بالوحدة الأساسية" : baseName)
                    + " — أقصى إدخال بهذه الوحدة: "
                    + maxEntered.stripTrailingZeros().toPlainString());
        };
        returnUnit.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view,
                                       int position, long id) {
                updateRemaining.run();
            }
            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        updateRemaining.run();
        CheckBox restock = new CheckBox(this);
        restock.setText("إعادة الصنف الصالح إلى المخزون");
        restock.setChecked(true);
        if (saleReturn) {
            form.addView(restock);
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(item.itemName + " — مرتجع جزئي أو كامل")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل المرتجع", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    java.math.BigDecimal entered;
                    long enteredScaled;
                    try {
                        entered = new java.math.BigDecimal(quantity.getText().toString().trim());
                        enteredScaled = QuantityMath.toScaled(entered);
                        if (enteredScaled <= 0) {
                            throw new IllegalArgumentException("الكمية يجب أن تكون موجبة");
                        }
                    } catch (RuntimeException exception) {
                        showMessage("أدخل كمية مرتجع موجبة حتى ست منازل عشرية");
                        return;
                    }
                    boolean returnToStock = saleReturn && restock.isChecked();
                    String selectedUnitId = unitIds.get(returnUnit.getSelectedItemPosition());
                    String fingerprint = invoice.invoiceId + "|" + line.lineId + "|"
                            + enteredScaled + "|" + selectedUnitId + "|" + returnToStock;
                    String operationKey;
                    try {
                        operationKey = pendingKey(saleReturn ? "sale-return" : "purchase-return",
                                fingerprint);
                    } catch (RuntimeException exception) {
                        showError("تعذر حفظ مفتاح منع التكرار", exception);
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            ReturnService.ReturnLine request = new ReturnService.ReturnLine(
                                    line.lineId, entered, selectedUnitId, returnToStock);
                            Invoice result = saleReturn
                                    ? new ReturnService(database).returnSale(invoice.invoiceId,
                                            Arrays.asList(request), operationKey)
                                    : new ReturnService(database).returnPurchase(invoice.invoiceId,
                                            Arrays.asList(request), operationKey);
                            boolean keyCleared = clearPendingKey(
                                    saleReturn ? "sale-return" : "purchase-return", operationKey);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("رُحّل المرتجع الجزئي/الكامل " + result.invoiceId
                                        + " بوحدة " + unitLabels.get(returnUnit.getSelectedItemPosition())
                                        + " مع تحديث المخزون والذمم والصندوق والربح"
                                        + pendingKeyWarning(keyCleared));
                            });
                        } catch (RuntimeException exception) {
                            showError("لم يُرحّل المرتجع؛ تحقق من المتبقي والمخزون", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showWithdrawalTypePicker() {
        new AlertDialog.Builder(this)
                .setTitle("مسحوبات المالك")
                .setItems(new String[]{"مسحوب نقدي", "مسحوب عيني من المخزون"},
                        (dialog, which) -> {
                            if (which == 0) {
                                showCashWithdrawalForm();
                            } else {
                                showInventoryWithdrawalPicker();
                            }
                        })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showCashWithdrawalForm() {
        LinearLayout form = createForm();
        EditText amount = addField(form, "المبلغ (أصغر وحدة نقدية)", true);
        Spinner currency = spinner(form, MoneyCurrency.all());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("مسحوب مالك نقدي")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    long value;
                    try {
                        value = parsePositive(amount.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    String code = currency.getSelectedItem().toString();
                    String fingerprint = value + "|" + code;
                    String operationKey;
                    try {
                        operationKey = pendingKey("owner-withdrawal-cash", fingerprint);
                    } catch (RuntimeException exception) {
                        showError("تعذر حفظ مفتاح منع التكرار", exception);
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            OwnerWithdrawal withdrawal = new OwnerWithdrawalService(database)
                                    .withdrawCash(value, code, operationKey);
                            boolean keyCleared = clearPendingKey(
                                    "owner-withdrawal-cash", operationKey);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("رُحّلت مسحوبات المالك " + withdrawal.withdrawalId
                                        + pendingKeyWarning(keyCleared));
                            });
                        } catch (RuntimeException exception) {
                            showError("لم تُرحّل المسحوبات", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showInventoryWithdrawalPicker() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.POST_WITHDRAWAL);
                List<InventoryItem> items = database.inventoryDao().getAllItems();
                runOnUiThread(() -> {
                    String[] labels = new String[items.size()];
                    for (int i = 0; i < items.size(); i++) {
                        InventoryItem item = items.get(i);
                        labels[i] = item.itemName + " — متوفر " + item.quantity;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("اختر الصنف")
                            .setItems(labels, (dialog, which) ->
                                    showInventoryWithdrawalQuantity(items.get(which)))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showError("تعذر قراءة المخزون", exception);
            }
        });
    }

    private void showInventoryWithdrawalQuantity(InventoryItem item) {
        EditText quantity = new EditText(this);
        quantity.setHint("الكمية المتاحة " + item.quantity);
        quantity.setInputType(InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("مسحوب عيني: " + item.itemName)
                .setView(quantity)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("ترحيل", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    long count;
                    try {
                        count = parsePositive(quantity.getText().toString());
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    String fingerprint = item.itemId + "|" + count;
                    String operationKey;
                    try {
                        operationKey = pendingKey("owner-withdrawal-kind", fingerprint);
                    } catch (RuntimeException exception) {
                        showError("تعذر حفظ مفتاح منع التكرار", exception);
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            OwnerWithdrawal withdrawal = new OwnerWithdrawalService(database)
                                    .withdrawInventory(item.itemId, count, operationKey);
                            boolean keyCleared = clearPendingKey(
                                    "owner-withdrawal-kind", operationKey);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("رُحّل المسحوب العيني " + withdrawal.withdrawalId
                                        + pendingKeyWarning(keyCleared));
                            });
                        } catch (RuntimeException exception) {
                            showError("لم يُرحّل المسحوب العيني", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private LinearLayout createForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, padding / 2, padding, 0);
        return form;
    }

    private EditText addField(LinearLayout form, String hint, boolean numeric) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT);
        form.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private Spinner spinner(LinearLayout form, List<String> values) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        form.addView(spinner);
        return spinner;
    }

    private static String[] partnerNames(List<BusinessPartner> partners) {
        String[] result = new String[partners.size()];
        for (int i = 0; i < partners.size(); i++) {
            result[i] = partners.get(i).name;
        }
        return result;
    }

    private java.math.BigDecimal parsePositiveQuantity(String raw) {
        try {
            java.math.BigDecimal value = new java.math.BigDecimal(raw.trim().replace(',', '.'));
            if (value.signum() <= 0) {
                throw new NumberFormatException();
            }
            QuantityMath.toScaled(value);
            return value;
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new IllegalArgumentException("أدخل كمية موجبة بحد أقصى ست منازل عشرية");
        }
    }

    private long parsePositive(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            if (value <= 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("أدخل عددًا صحيحًا أكبر من صفر");
        }
    }

    private long parseNonNegative(String raw) {
        if (raw.trim().isEmpty()) {
            return 0;
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("أدخل مبلغًا صحيحًا غير سالب");
        }
    }

    private String pendingKey(String operation, String fingerprint) {
        String prefName = "pending_accounting_" + operation;
        android.content.SharedPreferences prefs = getSharedPreferences(prefName, MODE_PRIVATE);
        String storedFingerprint = prefs.getString("fingerprint", null);
        String key = prefs.getString("key", null);
        if (fingerprint.equals(storedFingerprint) && key != null && !key.trim().isEmpty()) {
            return key;
        }
        key = UUID.randomUUID().toString();
        if (!prefs.edit().putString("fingerprint", fingerprint).putString("key", key).commit()) {
            throw new IllegalStateException("تعذر حفظ مفتاح منع التكرار");
        }
        return key;
    }

    private boolean clearPendingKey(String operation, String key) {
        android.content.SharedPreferences prefs = getSharedPreferences(
                "pending_accounting_" + operation, MODE_PRIVATE);
        return !key.equals(prefs.getString("key", null)) || prefs.edit().clear().commit();
    }

    private static String pendingKeyWarning(boolean cleared) {
        return cleared ? "" : "؛ حُفظت العملية، وتعذر تنظيف مفتاح منع التكرار. "
                + "أعد المحاولة بالمفتاح نفسه لتجنب التكرار";
    }

    private static String purchaseFingerprint(String supplierId, String currency,
                                              List<PurchaseService.PurchaseLine> lines,
                                              long directCosts, long paid) {
        StringBuilder value = new StringBuilder(supplierId).append('|').append(currency)
                .append('|').append(directCosts).append('|').append(paid);
        for (PurchaseService.PurchaseLine line : lines) {
            value.append('|').append(line.itemId).append(':')
                    .append(line.quantity).append(':').append(line.unitPrice);
        }
        return value.toString();
    }

    private void showError(String action, Exception exception) {
        String message = exception.getMessage();
        runOnUiThread(() -> showMessage(action + ": "
                + (message == null || message.trim().isEmpty() ? "تعذر تنفيذ العملية" : message)));
    }

    private void showMessage(String message) {
        if (!isFinishing()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

}
