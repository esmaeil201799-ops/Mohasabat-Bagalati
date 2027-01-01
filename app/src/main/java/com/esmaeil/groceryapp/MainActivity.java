package com.esmaeil.groceryapp;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Spinner;

import android.provider.ContactsContract;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final int MAX_BACKUP_BYTES = 20 * 1024 * 1024;

    private final ExecutorService databaseExecutor = Executors.newSingleThreadExecutor();
    private final List<InventoryItem> searchResults = new ArrayList<>();
    private final List<SaleService.SaleLine> saleCart = new ArrayList<>();
    private final List<String> saleCartLabels = new ArrayList<>();
    private AppDatabase database;
    private AutoCompleteTextView itemSearch;
    private EditText quantityInput;
    private Spinner saleUnitInput;
    private final List<String> saleUnitIds = new ArrayList<>();
    private ArrayAdapter<String> saleUnitAdapter;
    private TextView cashCollections;
    private TextView todaySales;
    private TextView netProfit;
    private TextView todayPurchases;
    private TextView partnerBalances;
    private TextView stockAlerts;
    private TextView accountingCloseStatus;
    private TextView saleCartSummary;
    private EditText partnerPhoneField;
    private EditText activeBarcodeField;
    private String saleCartCurrency;
    private String activePendingDraftId;
    private ArrayAdapter<String> itemAdapter;
    private InventoryItem selectedItem;
    private boolean autoAddScannedItem;
    private boolean settingScannedBarcode;
    private long barcodeLookupGeneration;
    private ActivityResultLauncher<Intent> importFileLauncher;
    private ActivityResultLauncher<Intent> exportFileLauncher;
    private ActivityResultLauncher<Intent> importRoomBackupLauncher;
    private ActivityResultLauncher<Intent> barcodeScannerLauncher;
    private ActivityResultLauncher<Intent> contactPickerLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SessionManager.hasSession()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_main);

        itemSearch = findViewById(R.id.etItemSearch);
        quantityInput = findViewById(R.id.etQuantity);
        saleUnitInput = findViewById(R.id.spSaleUnit);
        saleCartSummary = findViewById(R.id.tvSaleCart);
        saleCartSummary.setOnClickListener(view -> showSaleCartEditor());
        cashCollections = findViewById(R.id.tvCashBalance);
        todaySales = findViewById(R.id.tvTodaySales);
        netProfit = findViewById(R.id.tvNetProfit);
        todayPurchases = findViewById(R.id.tvTodayPurchases);
        partnerBalances = findViewById(R.id.tvPartnerBalances);
        stockAlerts = findViewById(R.id.tvStockAlerts);
        stockAlerts.setOnClickListener(view -> showLowStockItems());
        TextView expiryAlerts = findViewById(R.id.tvExpiryAlerts);
        expiryAlerts.setOnClickListener(view -> showExpiryItems());
        accountingCloseStatus = findViewById(R.id.tvAccountingCloseStatus);
        accountingCloseStatus.setOnClickListener(view -> showAccountingPeriodScheduleDialog());

        importFileLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null
                            && result.getData().getData() != null) {
                        importLegacyBackup(result.getData().getData());
                    }
                });
        barcodeScannerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        IntentResult scan = IntentIntegrator.parseActivityResult(
                                result.getResultCode(), result.getData());
                        String barcodeValue = scan == null ? null : scan.getContents();
                        if (barcodeValue != null && !barcodeValue.trim().isEmpty()) {
                            if (activeBarcodeField != null) {
                                activeBarcodeField.setText(barcodeValue.trim());
                            } else {
                                settingScannedBarcode = true;
                                itemSearch.setText(barcodeValue.trim());
                                settingScannedBarcode = false;
                                autoAddScannedItem = true;
                                loadItemByBarcode(barcodeValue.trim());
                            }
                        }
                    }
                });
        contactPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    Uri contactUri = result.getData() == null ? null : result.getData().getData();
                    if (result.getResultCode() == RESULT_OK && contactUri != null
                            && partnerPhoneField != null) {
                        try (Cursor cursor = getContentResolver().query(contactUri,
                                new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                                null, null, null)) {
                            if (cursor != null && cursor.moveToFirst()) {
                                partnerPhoneField.setText(cursor.getString(0));
                            }
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر قراءة رقم جهة الاتصال", exception);
                        }
                    }
                    partnerPhoneField = null;
                });
        exportFileLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null
                            && result.getData().getData() != null) {
                        exportLegacyBackup(result.getData().getData());
                    }
                });
        importRoomBackupLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null
                            && result.getData().getData() != null) {
                        requestRoomBackupRestore(result.getData().getData());
                    }
                });

        saleUnitAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new ArrayList<>());
        saleUnitAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        saleUnitInput.setAdapter(saleUnitAdapter);

        itemAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_dropdown_item_1line, new ArrayList<>());
        itemSearch.setAdapter(itemAdapter);
        itemSearch.setThreshold(1);
        itemSearch.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < searchResults.size()) {
                selectedItem = searchResults.get(position);
                loadSaleUnits(selectedItem);
            }
        });
        itemSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                selectedItem = null;
                if (!settingScannedBarcode) {
                    autoAddScannedItem = false;
                    barcodeLookupGeneration++;
                }
                saleUnitIds.clear();
                saleUnitAdapter.clear();
                loadItemSuggestions(value.toString());
            }

            @Override
            public void afterTextChanged(Editable value) {}
        });
        // USB/Bluetooth barcode readers usually type the code and finish with Enter.
        itemSearch.setOnKeyListener((view, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event != null && event.getAction() == KeyEvent.ACTION_UP) {
                    String scannedCode = itemSearch.getText().toString().trim();
                    if (!scannedCode.isEmpty()) {
                        autoAddScannedItem = true;
                        loadItemByBarcode(scannedCode);
                    }
                }
                return true;
            }
            return false;
        });


        findViewById(R.id.btnExecuteSale).setOnClickListener(view -> submitCashSale());
        findViewById(R.id.btnCreditSale).setOnClickListener(view -> askCustomerForCreditSale());
        findViewById(R.id.btnScanSaleBarcode).setOnClickListener(view -> openBarcodeScanner());
        findViewById(R.id.btnAddSaleLine).setOnClickListener(view -> addSelectedItemToSaleCart());
        findViewById(R.id.btnSavePendingSale).setOnClickListener(view -> savePendingSaleDraft());
        findViewById(R.id.btnOpenPendingSales).setOnClickListener(view -> showPendingSaleDrafts());
        findViewById(R.id.btnManageInventory).setOnClickListener(
                view -> showInventoryManagement());
        findViewById(R.id.btnManagePartners).setOnClickListener(
                view -> showPartnerTypePicker());
        findViewById(R.id.btnPartnerStatements).setOnClickListener(view ->
                startActivity(new Intent(this, PartnerStatementActivity.class)));
        findViewById(R.id.btnPartnerAging).setOnClickListener(view ->
                startActivity(new Intent(this, PartnerAgingActivity.class)));
        findViewById(R.id.btnAccountBalances).setOnClickListener(view ->
                startActivity(new Intent(this, AccountBalancesActivity.class)));
        findViewById(R.id.btnJournalEntries).setOnClickListener(view ->
                startActivity(new Intent(this, JournalEntriesActivity.class)));
        findViewById(R.id.btnItemMovementReport).setOnClickListener(view ->
                startActivity(new Intent(this, ItemMovementActivity.class)));
        findViewById(R.id.btnCloseAccountingPeriod).setEnabled(false);
        findViewById(R.id.btnScheduleAccountingClose).setEnabled(false);
        findViewById(R.id.btnExchangeRates).setOnClickListener(view -> showExchangeRateDialog());
        findViewById(R.id.btnArchiveManagement).setOnClickListener(view -> showArchiveManagement());
        findViewById(R.id.btnAccountingOperations).setOnClickListener(view ->
                startActivity(new Intent(this, AccountingOperationsActivity.class)));
        findViewById(R.id.btnOpenWebAccounting).setOnClickListener(view ->
                startActivity(new Intent(this, WebViewAccountingActivity.class)));
        findViewById(R.id.btnManageUsers).setOnClickListener(view -> showCreateUserDialog());
        findViewById(R.id.btnPrintStatement).setOnClickListener(view -> showSalesHistory());
        findViewById(R.id.btnShareReport).setOnClickListener(view -> requestLegacyExport());
        findViewById(R.id.btnImportLegacy).setOnClickListener(view -> requestLegacyImport());
        findViewById(R.id.btnRoomBackup).setOnClickListener(view -> showRoomBackupMenu());
        findViewById(R.id.btnAbout).setOnClickListener(
                view -> startActivity(new Intent(this, AboutActivity.class)));
        findViewById(R.id.btnLogout).setOnClickListener(view -> {
            SessionManager.clear();
            startActivity(new Intent(this, LoginActivity.class));
            finish();
        });

        initializeDatabaseForStartup();
    }

    private void initializeDatabaseForStartup() {
        AlertDialog progress = new AlertDialog.Builder(this)
                .setMessage("جارٍ فتح قاعدة البيانات المحلية...")
                .setCancelable(false)
                .create();
        progress.show();
        databaseExecutor.execute(() -> {
            AppDatabase opened = database;
            try {
                if (opened == null) {
                    opened = DatabaseStartup.open(getApplicationContext());
                    database = opened;
                }
                AppUser currentUser = SessionManager.currentUser(opened);
                if (currentUser == null) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        progress.dismiss();
                        startActivity(new Intent(this, LoginActivity.class));
                        finish();
                    });
                    return;
                }
                boolean canManageAccounting = SessionManager.isAllowed(currentUser.role,
                        SessionManager.Permission.MANAGE_ACCOUNTING);
                String scheduleWarning = null;
                try {
                    AccountingPeriodScheduler.scheduleNext(opened, this);
                } catch (RuntimeException exception) {
                    scheduleWarning = exception.getMessage();
                }
                String finalScheduleWarning = scheduleWarning;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (database != null) databaseExecutor.execute(database::close);
                        return;
                    }
                    progress.dismiss();
                    configureRoleBasedDashboard(currentUser);
                    Button closePeriodButton = findViewById(R.id.btnCloseAccountingPeriod);
                    Button scheduleCloseButton = findViewById(R.id.btnScheduleAccountingClose);
                    if (!canManageAccounting) {
                        closePeriodButton.setVisibility(View.GONE);
                        scheduleCloseButton.setVisibility(View.GONE);
                    } else {
                        closePeriodButton.setOnClickListener(
                                view -> showAccountingPeriodCloseDialog());
                        scheduleCloseButton.setOnClickListener(
                                view -> showAccountingPeriodScheduleDialog());
                        closePeriodButton.setEnabled(true);
                        scheduleCloseButton.setEnabled(true);
                    }
                    refreshDashboard();
                    loadItemSuggestions("");
                    if (finalScheduleWarning != null && !finalScheduleWarning.trim().isEmpty()) {
                        showMessage("تعذر تهيئة جدولة الإقفال: " + finalScheduleWarning);
                    }
                });
            } catch (RuntimeException exception) {
                if (opened != null && opened != database) {
                    try { opened.close(); } catch (RuntimeException closeError) {
                        exception.addSuppressed(closeError);
                    }
                }
                RuntimeException startupError = exception;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    showStartupDatabaseError(startupError);
                });
            }
        });
    }

    private void configureRoleBasedDashboard(AppUser user) {
        boolean canSell = SessionManager.isAllowed(user.role, SessionManager.Permission.POST_SALE);
        boolean canInventory = SessionManager.isAllowed(user.role, SessionManager.Permission.MANAGE_INVENTORY);
        boolean canPartners = SessionManager.isAllowed(user.role, SessionManager.Permission.MANAGE_PARTNERS);
        boolean canReports = SessionManager.isAllowed(user.role, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        boolean canAccounting = SessionManager.isAllowed(user.role, SessionManager.Permission.MANAGE_ACCOUNTING);
        boolean canUsers = SessionManager.isAllowed(user.role, SessionManager.Permission.MANAGE_USERS);
        boolean canBackups = SessionManager.isAllowed(user.role, SessionManager.Permission.MANAGE_BACKUPS);
        boolean canOps = canAccounting || canPartners
                || SessionManager.isAllowed(user.role, SessionManager.Permission.POST_PURCHASE)
                || SessionManager.isAllowed(user.role, SessionManager.Permission.RECEIVE_PAYMENT)
                || SessionManager.isAllowed(user.role, SessionManager.Permission.PAY_SUPPLIER)
                || SessionManager.isAllowed(user.role, SessionManager.Permission.POST_EXPENSE)
                || SessionManager.isAllowed(user.role, SessionManager.Permission.POST_RETURN);

        boolean canWorkShift = SessionManager.isAllowed(user.role,
                SessionManager.Permission.MANAGE_WORK_SHIFT);
        setDashboardVisibility(canAccounting || canWorkShift, R.id.btnOpenWebAccounting);
        setDashboardVisibility(canReports, R.id.tvCashBalance, R.id.tvTodaySales,
                R.id.tvNetProfit, R.id.tvTodayPurchases, R.id.tvPartnerBalances);
        setDashboardVisibility(canAccounting, R.id.tvAccountingCloseStatus);
        setDashboardVisibility(canInventory || canSell,
                R.id.tvStockAlerts, R.id.tvExpiryAlerts);
        setDashboardVisibility(canReports || canInventory || canSell, R.id.tvActivitySummary);
        setDashboardVisibility(canSell, R.id.etItemSearch, R.id.etQuantity, R.id.spSaleUnit,
                R.id.btnScanSaleBarcode, R.id.btnAddSaleLine, R.id.tvSaleCart,
                R.id.btnSavePendingSale, R.id.btnOpenPendingSales, R.id.btnExecuteSale,
                R.id.btnCreditSale, R.id.tvPointOfSale);
        setDashboardVisibility(canInventory, R.id.btnManageInventory);
        setDashboardVisibility(canPartners, R.id.btnManagePartners);
        setDashboardVisibility(canOps, R.id.btnAccountingOperations);
        setDashboardVisibility(canReports, R.id.btnPartnerStatements, R.id.btnPartnerAging, R.id.btnAccountBalances,
                R.id.btnItemMovementReport, R.id.btnJournalEntries,
                R.id.btnPrintStatement, R.id.tvLedgers);
        setDashboardVisibility(canAccounting, R.id.btnExchangeRates,
                R.id.btnScheduleAccountingClose, R.id.btnCloseAccountingPeriod);
        setDashboardVisibility(canAccounting || canInventory || canPartners,
                R.id.btnArchiveManagement);
        setDashboardVisibility(canUsers, R.id.btnManageUsers);
        setDashboardVisibility(canBackups, R.id.btnRoomBackup, R.id.btnShareReport,
                R.id.btnImportLegacy, R.id.tvBackupSettings);
        setDashboardVisibility(canInventory || canPartners || canOps,
                R.id.tvBusinessManagement);
        setDashboardVisibility(canSell || canInventory || canPartners || canOps || canReports,
                R.id.tvActivitySummary);
    }

    private void setDashboardVisibility(boolean visible, int... viewIds) {
        for (int viewId : viewIds) {
            View view = findViewById(viewId);
            if (view != null) view.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private void showStartupDatabaseError(RuntimeException exception) {
        String reason = exception.getMessage();
        String details = reason == null || reason.trim().isEmpty()
                ? "تعذر فتح قاعدة البيانات المحلية أو التحقق من سلامتها."
                : "تعذر فتح قاعدة البيانات المحلية: " + reason;
        new AlertDialog.Builder(this)
                .setTitle("تعذر بدء التطبيق")
                .setMessage(details + "\nلم تُحذف البيانات ولم يتم تجاوز الترحيلات.")
                .setCancelable(false)
                .setPositiveButton("إعادة المحاولة", (dialog, which) ->
                        initializeDatabaseForStartup())
                .setNegativeButton("العودة لتسجيل الدخول", (dialog, which) -> {
                    SessionManager.clear();
                    startActivity(new Intent(this, LoginActivity.class));
                    finish();
                })
                .show();
    }

    private void showAccountingPeriodScheduleDialog() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
                String saved = database.erpDao().getSetting(AccountingPeriodScheduler.SETTING_KEY);
                String last = database.erpDao().getSetting(AccountingPeriodScheduler.LAST_RESULT_KEY);
                runOnUiThread(() -> {
                    LinearLayout form = createForm();
                    Spinner mode = new Spinner(this);
                    String[] labels = {"إيقاف الجدولة", "إقفال يومي", "إقفال شهري"};
                    mode.setAdapter(new ArrayAdapter<>(this,
                            android.R.layout.simple_spinner_dropdown_item, labels));
                    form.addView(mode);
                    EditText time = addField(form, "وقت التنفيذ المحلي (HH:mm)", "23:55", false);
                    if (saved != null) {
                        String[] parts = saved.split("\\|", -1);
                        if (parts.length == 2) {
                            time.setText(parts[1]);
                            mode.setSelection("DAILY".equals(parts[0]) ? 1
                                    : "MONTHLY".equals(parts[0]) ? 2 : 0);
                        }
                    }
                    String status = AccountingPeriodScheduler.formatLastResult(last);
                    new AlertDialog.Builder(this)
                            .setTitle("جدولة الإقفال التلقائي")
                            .setMessage(status + "\nيُمنع الإقفال عند وجود فواتير معلقة أو قيود غير سليمة، "
                                    + "ويُحفظ سبب المنع لإرشادك قبل المحاولة التالية.")
                            .setView(form)
                            .setNegativeButton("إلغاء", null)
                            .setPositiveButton("حفظ الجدولة", (dialog, which) -> {
                                String selectedMode = mode.getSelectedItemPosition() == 1
                                        ? "DAILY" : mode.getSelectedItemPosition() == 2
                                        ? "MONTHLY" : "OFF";
                                String selectedTime = time.getText().toString().trim();
                                databaseExecutor.execute(() -> {
                                    try {
                                        SessionManager.require(database,
                                                SessionManager.Permission.MANAGE_ACCOUNTING);
                                        AccountingPeriodScheduler.configure(database, this,
                                                selectedMode, selectedTime);
                                        runOnUiThread(() -> showMessage("تم حفظ إعداد الإقفال التلقائي"));
                                    } catch (RuntimeException exception) {
                                        showDatabaseError("تعذر حفظ جدولة الإقفال", exception);
                                    }
                                });
                            }).show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر قراءة إعداد جدولة الإقفال", exception);
            }
        });
    }

    private void showAccountingPeriodCloseDialog() {
        Calendar previousMonth = Calendar.getInstance(
                java.util.TimeZone.getTimeZone("UTC"), Locale.ROOT);
        previousMonth.add(Calendar.MONTH, -1);
        String defaultPeriod = String.format(Locale.ROOT, "%04d-%02d",
                previousMonth.get(Calendar.YEAR), previousMonth.get(Calendar.MONTH) + 1);
        EditText periodInput = new EditText(this);
        periodInput.setSingleLine(true);
        periodInput.setHint("YYYY-MM");
        periodInput.setInputType(android.text.InputType.TYPE_CLASS_DATETIME
                | android.text.InputType.TYPE_DATETIME_VARIATION_DATE);
        periodInput.setText(defaultPeriod);
        new AlertDialog.Builder(this)
                .setTitle("إقفال فترة محاسبية")
                .setMessage("سيُفحص وجود فواتير معلقة وقيود غير مرحلة أو غير متوازنة. "
                        + "بعد الإقفال لن يُسمح بترحيل قيود جديدة إلى الشهر.")
                .setView(periodInput)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("فحص وإقفال", (dialog, which) -> {
                    String period = periodInput.getText().toString().trim();
                    databaseExecutor.execute(() -> {
                        try {
                            SessionManager.require(database,
                                    SessionManager.Permission.MANAGE_ACCOUNTING);
                            PeriodCloseService service = new PeriodCloseService(database);
                            boolean alreadyClosed = service.isMonthClosed(period);
                            service.closeMonth(period);
                            runOnUiThread(() -> showMessage(alreadyClosed
                                    ? "الفترة مقفلة مسبقاً"
                                    : "تم إقفال الفترة بنجاح بعد اجتياز الفحوص"));
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر إقفال الفترة؛ راجع سبب المنع", exception);
                        }
                    });
                }).show();
    }

    private void loadItemSuggestions(String query) {
        databaseExecutor.execute(() -> {
            try {
                List<InventoryItem> items = database.inventoryDao().searchItems(query.trim());
                runOnUiThread(() -> {
                    if (isFinishing()) {
                        return;
                    }
                    searchResults.clear();
                    searchResults.addAll(items);
                    itemAdapter.clear();
                    for (InventoryItem item : items) {
                        itemAdapter.add(item.itemName + " (المتوفر: " + QuantityMath.fromScaled(item.quantityScaled)
                                    .stripTrailingZeros().toPlainString() + "، السعر: " + item.sellingPrice
                                    + " " + item.currencyCode + ")");
                    }
                    itemAdapter.notifyDataSetChanged();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر قراءة الأصناف من Room", exception);
            }
        });
    }

    private void submitCashSale() {
        List<SaleService.SaleLine> lines = currentSaleLines();
        if (lines == null) return;
        databaseExecutor.execute(() -> {
            try {
                InventoryItem first = database.inventoryDao().getItem(lines.get(0).itemId);
                if (first == null) throw new IllegalArgumentException("الصنف غير موجود");
                String currency = first.currencyCode;
                long total = new SaleService(database).previewSaleTotal(lines, currency);
                runOnUiThread(() -> {
                    LinearLayout form = createForm();
                    EditText tender = addField(form, "المبلغ النقدي المستلم", Long.toString(total), true);
                    EditText customer = addField(form, "اسم العميل لربط الفاتورة بحسابه (اختياري عند السداد الكامل)", "", false);
                    new AlertDialog.Builder(this).setTitle("تحصيل قيمة الفاتورة")
                            .setMessage("إجمالي الفاتورة: " + total + " " + currency
                                    + "\nسيُحسب الباقي تلقائياً، ويُفحص رصيد الصندوق قبل اعتماده. "
                                    + "إذا كان المقبوض أقل من الإجمالي فالعميل مطلوب لترحيل المتبقي عليه. "
                                    + "إذا كان السداد كاملاً، يمكنك إدخال اسم العميل لعرض رصيده السابق والحالي دون إنشاء ذمة جديدة.")
                            .setView(form).setNegativeButton("إلغاء", null)
                            .setPositiveButton("متابعة", (dialog, which) -> {
                                try {
                                    long received = parseNonNegative(tender.getText().toString());
                                    String name = customer.getText().toString().trim();
                                    if (received >= total) {
                                        submitSale(0, name.isEmpty() ? null : name,
                                                true, false, received);
                                    } else {
                                        if (name.isEmpty()) {
                                            showMessage("اسم العميل مطلوب لترحيل المتبقي كآجل");
                                            return;
                                        }
                                        submitSale(received, name, false, false, null);
                                    }
                                } catch (IllegalArgumentException error) {
                                    showMessage(error.getMessage());
                                }
                            }).show();
                });
            } catch (RuntimeException error) {
                showDatabaseError("تعذر معاينة الفاتورة قبل التحصيل", error);
            }
        });
    }

    private void askCustomerForCreditSale() {
        LinearLayout form = createForm();
        EditText customer = addField(form, "اسم العميل (مطلوب عند وجود متبقي)", "", false);
        EditText paid = addField(form, "المبلغ المدفوع الآن (0 للبيع الآجل)", "0", true);
        new AlertDialog.Builder(this)
                .setTitle("بيع آجل أو جزئي")
                .setMessage("ستظهر ذمة العميل الحالية ومعاينة الرصيد بعد الفاتورة قبل الترحيل.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("معاينة الرصيد", (dialog, which) -> {
                    try {
                        long amount = parseNonNegative(paid.getText().toString());
                        String name = customer.getText().toString().trim();
                        if (name.isEmpty()) throw new IllegalArgumentException("اسم العميل مطلوب");
                        List<SaleService.SaleLine> lines = currentSaleLines();
                        if (lines == null) return;
                        databaseExecutor.execute(() -> {
                            try {
                                InventoryItem first = database.inventoryDao().getItem(lines.get(0).itemId);
                                if (first == null) throw new IllegalArgumentException("الصنف غير موجود");
                                String currency = first.currencyCode;
                                long total = new SaleService(database).previewSaleTotal(lines, currency);
                                if (amount > total) throw new IllegalArgumentException("المبلغ المدفوع يتجاوز إجمالي الفاتورة");
                                long due = total - amount;
                                BusinessPartner partner = database.erpDao().getActivePartnerByName(
                                        BusinessPartner.TYPE_CUSTOMER, name);
                                AppUser viewer = SessionManager.currentUser(database);
                                boolean canViewBalances = viewer != null && SessionManager.isAllowed(
                                        viewer.role, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                                long after = due;
                                String balancesText = canViewBalances
                                        ? "لا يوجد رصيد سابق مرحّل لهذا العميل."
                                        : "عرض رصيد العميل غير متاح لهذه الصلاحية.";
                                if (partner != null && canViewBalances) {
                                    PartnerBalanceService balances = new PartnerBalanceService(database);
                                    java.util.Map<String, Long> all = balances.getPostedBalances(partner.partnerId);
                                    after = balances.previewAfter(partner.partnerId, currency, due, 0);
                                    balancesText = "الرصيد السابق: YER " + Math.abs(all.get(MoneyCurrency.YER)) + " "
                                            + PartnerBalanceService.balanceLabel(BusinessPartner.TYPE_CUSTOMER, all.get(MoneyCurrency.YER))
                                            + " | SAR " + Math.abs(all.get(MoneyCurrency.SAR)) + " "
                                            + PartnerBalanceService.balanceLabel(BusinessPartner.TYPE_CUSTOMER, all.get(MoneyCurrency.SAR));
                                }
                                String finalText = balancesText + "\nإجمالي الفاتورة: " + total + " " + currency
                                        + "\nالمقبوض: " + amount + " " + currency
                                        + "\nالمتبقي: " + due + " " + currency
                                        + (canViewBalances
                                                ? "\nالرصيد بعد العملية: " + after + " " + currency
                                                        + "\n" + PartnerBalanceService.balanceLabel(
                                                                BusinessPartner.TYPE_CUSTOMER, after)
                                                : "\nمعاينة الرصيد بعد العملية غير متاحة لهذه الصلاحية.");
                                runOnUiThread(() -> new AlertDialog.Builder(this)
                                        .setTitle("معاينة رصيد العميل")
                                        .setMessage(finalText)
                                        .setNegativeButton("مراجعة", null)
                                        .setPositiveButton("اعتماد البيع", (d, w) ->
                                                submitSale(amount, name, false))
                                        .show());
                            } catch (RuntimeException error) {
                                showDatabaseError("تعذرت معاينة رصيد العميل", error);
                            }
                        });
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                    }
                })
                .show();
    }

    private List<SaleService.SaleLine> currentSaleLines() {
        if (!saleCart.isEmpty()) {
            return new ArrayList<>(saleCart);
        }
        if (selectedItem == null) {
            showMessage("اختر صنفًا أو أضفه إلى الفاتورة أولًا");
            return null;
        }
        try {
            java.math.BigDecimal quantity = parsePositiveQuantity(quantityInput.getText().toString());
            return java.util.Collections.singletonList(new SaleService.SaleLine(
                    selectedItem.itemId, quantity, selectedSaleUnitId()));
        } catch (IllegalArgumentException exception) {
            showMessage(exception.getMessage());
            return null;
        }
    }

    private void addSelectedItemToSaleCart() {
        if (selectedItem == null) {
            showMessage("اختر صنفًا من نتائج البحث أولًا");
            return;
        }
        java.math.BigDecimal quantity;
        try {
            quantity = parsePositiveQuantity(quantityInput.getText().toString());
        } catch (IllegalArgumentException exception) {
            showMessage(exception.getMessage());
            return;
        }
        if (saleCartCurrency != null
                && !saleCartCurrency.equals(selectedItem.currencyCode)) {
            showMessage("لا يمكن جمع عملتين مختلفتين في فاتورة واحدة");
            return;
        }
        for (int i = 0; i < saleCart.size(); i++) {
            SaleService.SaleLine line = saleCart.get(i);
            if (line.itemId.equals(selectedItem.itemId)
                    && java.util.Objects.equals(line.selectedUnitId, selectedSaleUnitId())) {
                long combinedScaled = Math.addExact(line.quantityScaled,
                        QuantityMath.toScaled(quantity));
                saleCart.set(i, new SaleService.SaleLine(line.itemId,
                        QuantityMath.fromScaled(combinedScaled), line.selectedUnitId));
                saleCartLabels.set(i, selectedItem.itemName + " × "
                        + QuantityMath.fromScaled(combinedScaled).stripTrailingZeros().toPlainString()
                        + " " + selectedSaleUnitName());
                refreshSaleCartSummary();
                clearSaleLineInput();
                return;
            }
        }
        saleCart.add(new SaleService.SaleLine(selectedItem.itemId, quantity, selectedSaleUnitId()));
        saleCartLabels.add(selectedItem.itemName + " × "
                + quantity.stripTrailingZeros().toPlainString() + " " + selectedSaleUnitName());
        saleCartCurrency = selectedItem.currencyCode;
        refreshSaleCartSummary();
        clearSaleLineInput();
    }


    private void savePendingSaleDraft() {
        if (saleCart.isEmpty() || saleCartCurrency == null) {
            showMessage("أضف أصنافاً قبل حفظ الفاتورة المعلقة");
            return;
        }
        EditText titleInput = new EditText(this);
        titleInput.setHint("اسم العميل أو وصف الفاتورة");
        new AlertDialog.Builder(this).setTitle("حفظ فاتورة معلقة")
                .setView(titleInput).setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", (dialog, which) -> {
                    String title = titleInput.getText().toString().trim();
                    List<SaleService.SaleLine> snapshot = new ArrayList<>(saleCart);
                    String currency = saleCartCurrency;
                    String draftId = activePendingDraftId;
                    databaseExecutor.execute(() -> {
                        try {
                            String savedId = new PendingSaleService(database).saveDraft(
                                    draftId, title, currency, snapshot);
                            activePendingDraftId = savedId;
                            runOnUiThread(() -> showMessage("حُفظت الفاتورة المعلقة"));
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر حفظ الفاتورة المعلقة", exception);
                        }
                    });
                }).show();
    }



    private void showArchiveManagement() {
        new AlertDialog.Builder(this).setTitle("الأرشيف والاستعادة")
                .setItems(new String[]{"الحسابات الموقوفة", "الأصناف الموقوفة",
                        "العملاء والموردون الموقوفون"},
                        (dialog, which) -> {
                            if (which == 0) showArchivedAccounts();
                            else if (which == 1) showArchivedItems();
                            else showArchivedPartners();
                        }).setNegativeButton("إغلاق", null).show();
    }

    private void showArchivedPartners() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
                List<BusinessPartner> partners = database.erpDao().getArchivedPartners();
                runOnUiThread(() -> {
                    if (partners.isEmpty()) {
                        showMessage("لا يوجد عملاء أو موردون موقوفون");
                        return;
                    }
                    String[] labels = new String[partners.size()];
                    for (int i = 0; i < partners.size(); i++) {
                        BusinessPartner partner = partners.get(i);
                        labels[i] = partner.name + " — "
                                + (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                ? "عميل" : "مورد");
                    }
                    new AlertDialog.Builder(this).setTitle("استعادة عميل أو مورد")
                            .setItems(labels, (dialog, which) -> {
                                BusinessPartner selected = partners.get(which);
                                EditText reason = new EditText(this);
                                reason.setHint("سبب الاستعادة");
                                new AlertDialog.Builder(this)
                                        .setTitle("تأكيد استعادة " + selected.name)
                                        .setView(reason).setNegativeButton("إلغاء", null)
                                        .setPositiveButton("استعادة", (d, w) ->
                                                databaseExecutor.execute(() -> {
                                                    try {
                                                        new PartnerArchiveService(database)
                                                                .restorePartner(selected.partnerId,
                                                                        reason.getText().toString());
                                                        runOnUiThread(() -> showMessage(
                                                                "تمت استعادة الطرف إلى قائمة العمل"));
                                                    } catch (RuntimeException error) {
                                                        showDatabaseError("تعذرت استعادة الطرف", error);
                                                    }
                                                })).show();
                            }).setNegativeButton("إغلاق", null).show();
                });
            } catch (RuntimeException error) {
                showDatabaseError("تعذر تحميل قائمة العملاء والموردين الموقوفين", error);
            }
        });
    }

    private void showArchivedAccounts() {
        databaseExecutor.execute(() -> {
            try {
                List<Account> accounts = database.accountDao().getArchivedAccounts();
                runOnUiThread(() -> {
                    if (accounts.isEmpty()) {
                        showMessage("لا توجد حسابات موقوفة");
                        return;
                    }
                    String[] labels = new String[accounts.size()];
                    for (int i = 0; i < accounts.size(); i++) {
                        labels[i] = accounts.get(i).accountName + " — " + accounts.get(i).accountId;
                    }
                    new AlertDialog.Builder(this).setTitle("استعادة حساب")
                            .setItems(labels, (dialog, which) -> {
                                Account selected = accounts.get(which);
                                EditText reason = new EditText(this);
                                reason.setHint("سبب الاستعادة");
                                new AlertDialog.Builder(this).setTitle("تأكيد استعادة الحساب")
                                        .setMessage(selected.accountName)
                                        .setView(reason).setNegativeButton("إلغاء", null)
                                        .setPositiveButton("استعادة", (d, w) ->
                                                databaseExecutor.execute(() -> {
                                                    try {
                                                        new AccountCatalogService(database).restoreAccount(
                                                                selected.accountId,
                                                                reason.getText().toString());
                                                        runOnUiThread(() -> showMessage("تمت استعادة الحساب"));
                                                    } catch (RuntimeException error) {
                                                        showDatabaseError("تعذرت استعادة الحساب", error);
                                                    }
                                                })).show();
                            }).setNegativeButton("إغلاق", null).show();
                });
            } catch (RuntimeException error) {
                showDatabaseError("تعذر تحميل الحسابات الموقوفة", error);
            }
        });
    }

    private void showArchivedItems() {
        databaseExecutor.execute(() -> {
            try {
                List<InventoryItem> items = database.inventoryDao().getArchivedItems();
                runOnUiThread(() -> {
                    if (items.isEmpty()) {
                        showMessage("لا توجد أصناف موقوفة");
                        return;
                    }
                    String[] labels = new String[items.size()];
                    for (int i = 0; i < items.size(); i++) {
                        labels[i] = items.get(i).itemName + " — " + items.get(i).itemId;
                    }
                    new AlertDialog.Builder(this).setTitle("استعادة صنف")
                            .setItems(labels, (dialog, which) -> {
                                InventoryItem selected = items.get(which);
                                EditText reason = new EditText(this);
                                reason.setHint("سبب الاستعادة");
                                new AlertDialog.Builder(this).setTitle("تأكيد استعادة الصنف")
                                        .setMessage(selected.itemName)
                                        .setView(reason).setNegativeButton("إلغاء", null)
                                        .setPositiveButton("استعادة", (d, w) ->
                                                databaseExecutor.execute(() -> {
                                                    try {
                                                        new InventoryCatalogService(database).restoreItem(
                                                                selected.itemId,
                                                                reason.getText().toString());
                                                        runOnUiThread(() -> showMessage("تمت استعادة الصنف"));
                                                    } catch (RuntimeException error) {
                                                        showDatabaseError("تعذرت استعادة الصنف", error);
                                                    }
                                                })).show();
                            }).setNegativeButton("إغلاق", null).show();
                });
            } catch (RuntimeException error) {
                showDatabaseError("تعذر تحميل الأصناف الموقوفة", error);
            }
        });
    }

    private void showExchangeRateDialog() {
        EditText rateInput = new EditText(this);
        rateInput.setHint("عدد الريالات اليمنية لكل 1 ريال سعودي");
        rateInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText reasonInput = new EditText(this);
        reasonInput.setHint("سبب تحديث السعر");
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(24, 8, 24, 8);
        content.addView(rateInput);
        content.addView(reasonInput);
        new AlertDialog.Builder(this).setTitle("تسجيل سعر صرف تاريخي SAR / YER")
                .setView(content).setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ السعر", (dialog, which) -> {
                    try {
                        java.math.BigDecimal rate = new java.math.BigDecimal(
                                rateInput.getText().toString().trim().replace(',', '.'));
                        String reason = reasonInput.getText().toString().trim();
                        databaseExecutor.execute(() -> {
                            try {
                                new ExchangeRateService(database).setSarToYerRate(
                                        rate, System.currentTimeMillis(), reason);
                                runOnUiThread(() -> showMessage(
                                        "تم حفظ سعر الصرف الجديد دون تغيير أسعار الفواتير السابقة"));
                            } catch (RuntimeException exception) {
                                showDatabaseError("تعذر حفظ سعر الصرف", exception);
                            }
                        });
                    } catch (NumberFormatException exception) {
                        showMessage("أدخل سعر صرف رقميًا صحيحًا");
                    }
                }).show();
    }

    private void showPendingSaleDrafts() {
        databaseExecutor.execute(() -> {
            try {
                List<PendingSaleService.PendingSaleDraft> drafts =
                        new PendingSaleService(database).getDrafts();
                runOnUiThread(() -> {
                    if (drafts.isEmpty()) {
                        showMessage("لا توجد فواتير معلقة محفوظة");
                        return;
                    }
                    String[] labels = new String[drafts.size()];
                    for (int i = 0; i < drafts.size(); i++) {
                        PendingSaleService.PendingSaleDraft draft = drafts.get(i);
                        labels[i] = draft.title + " — " + draft.lines.size()
                                + " أصناف — " + MoneyCurrency.displayName(draft.currencyCode);
                    }
                    new AlertDialog.Builder(this).setTitle("الفواتير المعلقة")
                            .setItems(labels, (dialog, which) ->
                                    switchToPendingSaleDraft(drafts.get(which)))
                            .setNegativeButton("إغلاق", null).show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل الفواتير المعلقة", exception);
            }
        });
    }

    private void switchToPendingSaleDraft(PendingSaleService.PendingSaleDraft chosen) {
        List<SaleService.SaleLine> current = new ArrayList<>(saleCart);
        String currentCurrency = saleCartCurrency;
        String currentId = activePendingDraftId;
        databaseExecutor.execute(() -> {
            try {
                PendingSaleService service = new PendingSaleService(database);
                if (!current.isEmpty()) {
                    String currentTitle = currentId == null ? "مسودة تلقائية محفوظة"
                            : service.loadDraft(currentId).title;
                    service.saveDraft(currentId, currentTitle, currentCurrency, current);
                }
                PendingSaleService.PendingSaleDraft loaded = service.loadDraft(chosen.draftId);
                List<String> labels = new ArrayList<>();
                for (SaleService.SaleLine line : loaded.lines) {
                    InventoryItem item = database.inventoryDao().getItem(line.itemId);
                    String name = item == null ? line.itemId : item.itemName;
                    String unitName = line.selectedUnitId == null ? "الوحدة الأساسية"
                            : database.inventoryDao().getUnitName(line.selectedUnitId);
                    labels.add(name + " × " + QuantityMath.fromScaled(line.quantityScaled)
                            .stripTrailingZeros().toPlainString() + " "
                            + (unitName == null ? "" : unitName));
                }
                runOnUiThread(() -> {
                    saleCart.clear();
                    saleCart.addAll(loaded.lines);
                    saleCartLabels.clear();
                    saleCartLabels.addAll(labels);
                    saleCartCurrency = loaded.currencyCode;
                    activePendingDraftId = loaded.draftId;
                    refreshSaleCartSummary();
                    showMessage("تم فتح الفاتورة: " + loaded.title);
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر فتح الفاتورة المعلقة", exception);
            }
        });
    }

    private void clearSaleLineInput() {
        quantityInput.setText("");
        itemSearch.setText("");
    }

    private void showSaleCartEditor() {
        if (saleCart.isEmpty()) {
            showMessage("فاتورة البيع المباشر فارغة");
            return;
        }
        new AlertDialog.Builder(this).setTitle("تعديل أصناف فاتورة البيع")
                .setItems(saleCartLabels.toArray(new String[0]),
                        (dialog, which) -> editSaleCartLine(which))
                .setNegativeButton("إغلاق", null).show();
    }

    private void editSaleCartLine(int index) {
        if (index < 0 || index >= saleCart.size()) return;
        SaleService.SaleLine line = saleCart.get(index);
        databaseExecutor.execute(() -> {
            try {
                InventoryItem item = database.inventoryDao().getItem(line.itemId);
                String unitName = line.selectedUnitId == null ? "الوحدة الأساسية"
                        : database.inventoryDao().getUnitName(line.selectedUnitId);
                String label = (item == null ? line.itemId : item.itemName)
                        + (unitName == null ? "" : " — " + unitName);
                runOnUiThread(() -> {
                    EditText quantity = new EditText(this);
                    quantity.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                            | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                    quantity.setText(QuantityMath.fromScaled(line.quantityScaled)
                            .stripTrailingZeros().toPlainString());
                    new AlertDialog.Builder(this).setTitle("تعديل كمية " + label)
                            .setView(quantity).setNegativeButton("إلغاء", null)
                            .setNeutralButton("حذف الصنف", (d, w) -> {
                                if (index < saleCart.size()) {
                                    saleCart.remove(index);
                                    saleCartLabels.remove(index);
                                    if (saleCart.isEmpty()) saleCartCurrency = null;
                                    refreshSaleCartSummary();
                                }
                            }).setPositiveButton("حفظ الكمية", (d, w) -> {
                                try {
                                    java.math.BigDecimal updated = parsePositiveQuantity(
                                            quantity.getText().toString());
                                    if (index < saleCart.size()) {
                                        SaleService.SaleLine old = saleCart.get(index);
                                        saleCart.set(index, new SaleService.SaleLine(
                                                old.itemId, updated, old.selectedUnitId));
                                        saleCartLabels.set(index, (item == null ? old.itemId
                                                : item.itemName) + " × "
                                                + updated.stripTrailingZeros().toPlainString()
                                                + " " + (unitName == null ? "" : unitName));
                                        refreshSaleCartSummary();
                                    }
                                } catch (RuntimeException error) {
                                    showMessage("الكمية غير صحيحة؛ لم يتغير الصنف");
                                }
                            }).show();
                });
            } catch (RuntimeException error) {
                showDatabaseError("تعذر تحميل بيانات الصنف لتعديل الفاتورة", error);
            }
        });
    }

    private void refreshSaleCartSummary() {
        if (saleCartSummary == null) {
            return;
        }
        if (saleCart.isEmpty()) {
            saleCartSummary.setText("لم تُضف أصناف إلى الفاتورة");
            return;
        }
        StringBuilder text = new StringBuilder("أصناف الفاتورة:\n");
        for (String line : saleCartLabels) {
            text.append("• ").append(line).append('\n');
        }
        saleCartSummary.setText(text.toString() + "\nاضغط هنا لتعديل الكميات أو حذف صنف قبل اعتماد البيع.");
    }

    private void submitSale(long amountPaid, String customerName, boolean payFullAmount) {
        submitSale(amountPaid, customerName, payFullAmount, false);
    }

    private void submitSale(long amountPaid, String customerName, boolean payFullAmount,
                            boolean belowCostConfirmed) {
        submitSale(amountPaid, customerName, payFullAmount, belowCostConfirmed, null);
    }

    private void submitSale(long amountPaid, String customerName, boolean payFullAmount,
                            boolean belowCostConfirmed, Long cashTendered) {
        List<SaleService.SaleLine> lines = currentSaleLines();
        if (lines == null) {
            return;
        }
        if (!belowCostConfirmed) {
            databaseExecutor.execute(() -> {
                StringBuilder warnings = new StringBuilder();
                boolean needsApproval = false;
                for (SaleService.SaleLine line : lines) {
                    InventoryItem item = database.inventoryDao().getItem(line.itemId);
                    if (item != null && item.sellingPrice <= item.purchasePriceAverage) {
                        needsApproval = true;
                        long difference = item.purchasePriceAverage - item.sellingPrice;
                        warnings.append("• ").append(item.itemName)
                                .append(": سعر الشراء ").append(item.purchasePriceAverage)
                                .append(" ").append(item.currencyCode)
                                .append("، سعر البيع ").append(item.sellingPrice)
                                .append("، الفرق ").append(difference)
                                .append(difference == 0 ? " (دون ربح)" : " (خسارة للوحدة)")
                                .append("\\n");
                    }
                }
                AppUser actor = SessionManager.currentUser(database);
                boolean authorized = actor != null && SessionManager.isAllowed(
                        actor.role, SessionManager.Permission.APPROVE_BELOW_COST_SALE);
                boolean finalNeedsApproval = needsApproval;
                String warningText = warnings.toString();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (!finalNeedsApproval) {
                        submitSale(amountPaid, customerName, payFullAmount, true, cashTendered);
                    } else if (!authorized) {
                        showMessage("توجد أصناف بسعر بيع أقل من أو يساوي سعر الشراء. يلزم اعتماد المالك أو المدير؛ لم يُرحّل البيع.");
                    } else {
                        new AlertDialog.Builder(this)
                                .setTitle("تحذير سعر البيع")
                                .setMessage(warningText + "\\nلا يُعتمد البيع إلا بتأكيد المالك/المدير. سينعكس الفرق في ربح الفاتورة.")
                                .setNegativeButton("مراجعة الأسعار", null)
                                .setPositiveButton("تأكيد البيع رغم التحذير", (dialog, which) ->
                                        submitSale(amountPaid, customerName, payFullAmount, true, cashTendered))
                                .show();
                    }
                });
            });
            return;
        }
        Button cashButton = findViewById(R.id.btnExecuteSale);
        Button creditButton = findViewById(R.id.btnCreditSale);
        Button addLineButton = findViewById(R.id.btnAddSaleLine);
        cashButton.setEnabled(false);
        creditButton.setEnabled(false);
        addLineButton.setEnabled(false);
        databaseExecutor.execute(() -> {
            try {
                InventoryItem firstItem = database.inventoryDao().getItem(lines.get(0).itemId);
                if (firstItem == null) {
                    throw new IllegalArgumentException("الصنف غير موجود");
                }
                String saleCurrency = firstItem.currencyCode;
                StringBuilder fingerprintBuilder = new StringBuilder(saleCurrency).append('|')
                        .append(payFullAmount ? "FULL" : amountPaid).append('|')
                        .append(cashTendered == null ? "NO_TENDER" : "TENDER:" + cashTendered).append('|')
                        .append(customerName == null ? "" : customerName.trim()
                                .toLowerCase(Locale.ROOT));
                for (SaleService.SaleLine line : lines) {
                    fingerprintBuilder.append('|').append(line.itemId)
                            .append(':').append(line.quantityScaled)
                            .append(':').append(line.selectedUnitId);
                }
                String fingerprint = fingerprintBuilder.toString();
                SharedPreferences pendingSale = getSharedPreferences(
                        "pending_sale", MODE_PRIVATE);
                String storedFingerprint = pendingSale.getString("fingerprint", null);
                String operationKey = fingerprint.equals(storedFingerprint)
                        ? pendingSale.getString("operation_key", null) : null;
                if (operationKey == null || operationKey.trim().isEmpty()) {
                    operationKey = UUID.randomUUID().toString();
                    boolean saved = pendingSale.edit()
                            .putString("fingerprint", fingerprint)
                            .putString("operation_key", operationKey)
                            .commit();
                    if (!saved) {
                        throw new IllegalStateException("تعذر حفظ مفتاح إعادة المحاولة؛ لم يُرحّل البيع");
                    }
                }
                SaleService saleService = new SaleService(database);
                Invoice invoice = cashTendered != null
                        ? saleService.postSaleWithCashTender(lines, cashTendered,
                                customerName, saleCurrency, operationKey)
                        : payFullAmount
                                ? saleService.postSaleFullyPaid(lines, customerName,
                                        saleCurrency, operationKey)
                                : saleService.postSale(lines, amountPaid, customerName,
                                        saleCurrency, operationKey);
                String completedDraftId = activePendingDraftId;
                if (completedDraftId != null) {
                    try {
                        new PendingSaleService(database).deleteDraft(completedDraftId);
                    } catch (RuntimeException draftCleanupError) {
                        runOnUiThread(() -> showMessage(
                                "تم البيع، لكن بقيت نسخة المسودة محفوظة: "
                                        + draftCleanupError.getMessage()));
                    }
                }
                boolean pendingCleared = pendingSale.edit().clear().commit();
                String resultMessage = "تم حفظ الفاتورة " + invoice.invoiceId;
                if (cashTendered != null && cashTendered > invoice.total) {
                    resultMessage += "؛ الباقي للعميل: "
                            + Math.subtractExact(cashTendered, invoice.total) + " " + saleCurrency;
                }
                if (!pendingCleared) {
                    resultMessage += "؛ احتُفظ بمفتاح إعادة المحاولة لتجنب التكرار";
                }
                String finalResultMessage = resultMessage;
                AppUser documentViewer = SessionManager.currentUser(database);
                boolean canOpenInvoiceDocument = documentViewer != null
                        && SessionManager.isAllowed(documentViewer.role,
                                SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        if (canOpenInvoiceDocument) {
                            new AlertDialog.Builder(this)
                                    .setTitle("تم اعتماد فاتورة البيع")
                                    .setMessage(finalResultMessage)
                                    .setPositiveButton("عرض الفاتورة / الطباعة", (dialog, which) ->
                                            startActivity(new Intent(this, SourceDocumentActivity.class)
                                                    .putExtra("sourceType", "SALE")
                                                    .putExtra("sourceId", invoice.invoiceId)))
                                    .setNegativeButton("إغلاق", null)
                                    .show();
                        } else {
                            showMessage(finalResultMessage);
                        }
                        saleCart.clear();
                        saleCartLabels.clear();
                        saleCartCurrency = null;
                        activePendingDraftId = null;
                        refreshSaleCartSummary();
                        quantityInput.setText("");
                        itemSearch.setText("");
                        refreshDashboard();
                        loadItemSuggestions("");
                    }
                });
            } catch (RuntimeException exception) {
                showDatabaseError("لم يُحفظ البيع", exception);
            } finally {
                runOnUiThread(() -> {
                    cashButton.setEnabled(true);
                    creditButton.setEnabled(true);
                    addLineButton.setEnabled(true);
                });
            }
        });
    }

    private void refreshDashboard() {
        Calendar calendar = Calendar.getInstance();
        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        long dayStart = calendar.getTimeInMillis();
        calendar.add(Calendar.DAY_OF_YEAR, 1);
        long dayEnd = calendar.getTimeInMillis();

        databaseExecutor.execute(() -> {
            try {
                List<InventoryItem> lowStock = database.inventoryDao().getLowStockItems();
                List<InventoryItem> expiring = new ExpiryAlertService(database)
                        .getUpcomingExpiryItems(ExpiryAlertService.epochDayUtc(System.currentTimeMillis()));
                String closeSchedule = database.erpDao().getSetting(
                        AccountingPeriodScheduler.SETTING_KEY);
                String closeResult = database.erpDao().getSetting(
                        AccountingPeriodScheduler.LAST_RESULT_KEY);
                String closeStatus = closeSchedule == null
                        ? "الإقفال التلقائي غير مفعّل — اضغط لضبطه"
                        : "الجدولة: " + ("DAILY".equals(closeSchedule.split("\\|", -1)[0])
                                ? "يومي" : "شهري") + " — "
                                + AccountingPeriodScheduler.formatLastResult(closeResult);
                boolean financialAccess = false;
                long salesYer = 0;
                long salesSar = 0;
                long purchasesYer = 0;
                long purchasesSar = 0;
                long receivablesYer = 0;
                long receivablesSar = 0;
                long payablesYer = 0;
                long payablesSar = 0;
                long collectionsYer = 0;
                long collectionsSar = 0;
                String netIncomeYer = "0";
                String netIncomeSar = "0";
                try {
                    SessionManager.require(database,
                            SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                    financialAccess = true;
                    salesYer = database.erpDao().getSalesTotal(
                            dayStart, dayEnd, MoneyCurrency.YER);
                    salesSar = database.erpDao().getSalesTotal(
                            dayStart, dayEnd, MoneyCurrency.SAR);
                    purchasesYer = database.erpDao().getPurchasesTotal(
                            dayStart, dayEnd, MoneyCurrency.YER);
                    purchasesSar = database.erpDao().getPurchasesTotal(
                            dayStart, dayEnd, MoneyCurrency.SAR);
                    receivablesYer = Math.max(0L, database.erpDao().getPostedPartnerNetBalance(
                            BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.YER));
                    receivablesSar = Math.max(0L, database.erpDao().getPostedPartnerNetBalance(
                            BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.SAR));
                    payablesYer = Math.max(0L, database.erpDao().getPostedPartnerNetBalance(
                            BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.YER));
                    payablesSar = Math.max(0L, database.erpDao().getPostedPartnerNetBalance(
                            BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.SAR));
                    collectionsYer = database.erpDao().getCashBalance(MoneyCurrency.YER);
                    collectionsSar = database.erpDao().getCashBalance(MoneyCurrency.SAR);
                    SimpleDateFormat utcFormat = new SimpleDateFormat(
                            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
                    utcFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
                    String periodStart = utcFormat.format(new Date(dayStart));
                    String periodEnd = utcFormat.format(new Date(dayEnd));
                    List<PostedAccountLineRow> postedLines = database.accountDao()
                            .getPostedAccountLinesForPeriod(periodStart, periodEnd);
                    for (FinancialStatementService.CurrencyStatements statement
                            : FinancialStatementService.buildForPeriod(
                                    postedLines, periodStart, periodEnd)) {
                        if (MoneyCurrency.YER.equals(statement.currencyCode)) {
                            netIncomeYer = statement.netIncome.toPlainString();
                        } else if (MoneyCurrency.SAR.equals(statement.currencyCode)) {
                            netIncomeSar = statement.netIncome.toPlainString();
                        }
                    }
                } catch (SecurityException ignored) {
                    // Stock alerts are operational information and remain visible to cashiers.
                }
                final boolean canViewFinancials = financialAccess;
                final long finalSalesYer = salesYer;
                final long finalSalesSar = salesSar;
                final long finalPurchasesYer = purchasesYer;
                final long finalPurchasesSar = purchasesSar;
                final long finalReceivablesYer = receivablesYer;
                final long finalReceivablesSar = receivablesSar;
                final long finalPayablesYer = payablesYer;
                final long finalPayablesSar = payablesSar;
                final long finalCollectionsYer = collectionsYer;
                final long finalCollectionsSar = collectionsSar;
                final String finalNetIncomeYer = netIncomeYer;
                final String finalNetIncomeSar = netIncomeSar;
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        if (canViewFinancials) {
                            todaySales.setText("مبيعات اليوم — YER: " + finalSalesYer
                                    + "، SAR: " + finalSalesSar);
                            cashCollections.setText("رصيد الصندوق — YER: " + finalCollectionsYer
                                    + "، SAR: " + finalCollectionsSar);
                            netProfit.setText("نتيجة اليوم المحاسبية — YER: "
                                    + finalNetIncomeYer + "، SAR: " + finalNetIncomeSar);
                            todayPurchases.setText("مشتريات اليوم — YER: " + finalPurchasesYer
                                    + "، SAR: " + finalPurchasesSar);
                            partnerBalances.setText("ذمم العملاء — YER: " + finalReceivablesYer
                                    + "، SAR: " + finalReceivablesSar
                                    + " | ذمم الموردين — YER: " + finalPayablesYer
                                    + "، SAR: " + finalPayablesSar);
                        } else {
                            todaySales.setText("مبيعات اليوم — غير متاحة لهذه الصلاحية");
                            cashCollections.setText("رصيد الصندوق — غير متاح لهذه الصلاحية");
                            netProfit.setText("نتيجة اليوم المحاسبية — غير متاحة لهذه الصلاحية");
                            todayPurchases.setText("مشتريات اليوم — غير متاحة لهذه الصلاحية");
                            partnerBalances.setText("ذمم العملاء والموردين — غير متاحة لهذه الصلاحية");
                        }
                        stockAlerts.setText(lowStock.isEmpty()
                                ? "المخزون: لا توجد أصناف قاربت النفاد"
                                : "تنبيه مخزون: " + lowStock.size()
                                + " صنف عند حد إعادة الطلب أو أقل — اضغط للمراجعة");
                        TextView expiryAlertsView = findViewById(R.id.tvExpiryAlerts);
                        expiryAlertsView.setText(expiring.isEmpty()
                                ? "الصلاحية: لا توجد أصناف تنتهي خلال مدة التنبيه"
                                : "تنبيه صلاحية: " + expiring.size()
                                + " صنف تنتهي صلاحيته خلال الأيام المحددة — اضغط للمراجعة");
                        accountingCloseStatus.setText(closeStatus);
                    }
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل مؤشرات Room", exception);
            }
        });
    }

    private void showExpiryItems() {
        databaseExecutor.execute(() -> {
            try {
                List<InventoryItem> items = new ExpiryAlertService(database)
                        .getUpcomingExpiryItems(ExpiryAlertService.epochDayUtc(System.currentTimeMillis()));
                AppUser actor = SessionManager.currentUser(database);
                final boolean canManageInventory = actor != null && SessionManager.isAllowed(
                        actor.role, SessionManager.Permission.MANAGE_INVENTORY);
                ArrayList<String> labels = new ArrayList<>();
                for (InventoryItem item : items) {
                    String unit = item.baseUnitId == null ? null
                            : database.inventoryDao().getUnitName(item.baseUnitId);
                    labels.add(item.itemName + " — الصلاحية: " + item.expiryDate
                            + " — المتاح: "
                            + QuantityMath.fromScaled(item.quantityScaled)
                                    .stripTrailingZeros().toPlainString()
                            + (unit == null ? "" : " " + unit));
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (labels.isEmpty()) {
                        showMessage("لا توجد أصناف تنتهي صلاحيتها خلال مدة التنبيه الحالية.");
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("الأصناف القريبة من انتهاء الصلاحية")
                            .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                                if (which >= 0 && which < items.size()) {
                                    InventoryItem item = items.get(which);
                                    if (canManageInventory) showItemActions(item);
                                }
                            })
                            .setPositiveButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل تنبيهات الصلاحية", exception);
            }
        });
    }

    private void showLowStockItems() {
        databaseExecutor.execute(() -> {
            try {
                List<InventoryItem> items = database.inventoryDao().getLowStockItems();
                AppUser actor = SessionManager.currentUser(database);
                boolean canManageInventory = actor != null && SessionManager.isAllowed(
                        actor.role, SessionManager.Permission.MANAGE_INVENTORY);
                String[] labels = new String[items.size()];
                StringBuilder readOnlySummary = new StringBuilder();
                for (int i = 0; i < items.size(); i++) {
                    InventoryItem item = items.get(i);
                    String state = item.quantityScaled <= 0 ? "نفد المخزون" : "قارب النفاد";
                    String unit = database.inventoryDao().getUnitName(item.baseUnitId);
                    labels[i] = state + " — " + item.itemName + " — المتاح "
                            + QuantityMath.fromScaled(item.quantityScaled).stripTrailingZeros().toPlainString()
                            + " — حد التنبيه " + item.minStockAlert + " " + (unit == null ? "" : unit);
                    if (i > 0) {
                        readOnlySummary.append('\n');
                    }
                    readOnlySummary.append(labels[i]);
                }
                runOnUiThread(() -> {
                    if (items.isEmpty()) {
                        showMessage("لا توجد أصناف عند حد التنبيه أو أقل");
                        return;
                    }
                    AlertDialog.Builder builder = new AlertDialog.Builder(this)
                            .setTitle("تنبيهات إعادة الطلب");
                    if (canManageInventory) {
                        builder.setItems(labels, (dialog, which) -> showItemActions(items.get(which)))
                                .setPositiveButton("مراجعة المخزون",
                                        (dialog, which) -> showInventoryManagement());
                    } else {
                        builder.setMessage(readOnlySummary.toString())
                                .setPositiveButton("إغلاق", null);
                    }
                    builder.setNegativeButton("إغلاق", null).show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل تنبيهات المخزون", exception);
            }
        });
    }
    private void showInventoryManagement() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database,
                        SessionManager.Permission.MANAGE_INVENTORY);
                List<InventoryItem> items = database.inventoryDao().getAllItems();
                runOnUiThread(() -> {
                    if (isFinishing()) {
                        return;
                    }
                    String[] labels = new String[items.size()];
                    for (int i = 0; i < items.size(); i++) {
                        InventoryItem item = items.get(i);
                        labels[i] = item.itemName + " — مخزون: " + item.quantity
                                + " — بيع: " + item.sellingPrice + " " + item.currencyCode;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("الأصناف النشطة")
                            .setItems(labels, (dialog, which) -> showItemActions(items.get(which)))
                            .setPositiveButton("إضافة صنف", (dialog, which) -> showItemEditor(null))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر قراءة المخزون", exception);
            }
        });
    }

    private void showItemActions(InventoryItem item) {
        new AlertDialog.Builder(this)
                .setTitle(item.itemName)
                .setItems(new String[]{"تعديل البيانات", "إدارة وحدات الصنف",
                        "إدارة الباركودات", "تسجيل رصيد افتتاحي",
                        "تسوية الجرد الفعلي", "حركة الصنف (دخول/خروج/رصيد)",
                        "إلغاء تنشيط"},
                        (dialog, which) -> {
                            if (which == 0) {
                                showItemEditor(item);
                            } else if (which == 1) {
                                showUnitConversionManagement(item);
                            } else if (which == 2) {
                                showItemBarcodes(item);
                            } else if (which == 3) {
                                showOpeningStockDialog(item);
                            } else if (which == 4) {
                                showStockAdjustmentDialog(item);
                            } else if (which == 5) {
                                showItemMovements(item);
                            } else {
                                new AlertDialog.Builder(this)
                                        .setMessage("سيُخفى الصنف دون حذف سجلاته أو فواتيره.")
                                        .setNegativeButton("إلغاء", null)
                                        .setPositiveButton("إلغاء التنشيط", (confirm, selected) ->
                                                databaseExecutor.execute(() -> {
                                                    try {
                                                        SessionManager.require(database,
                                                                SessionManager.Permission.MANAGE_INVENTORY);
                                                        if (database.inventoryDao()
                                                                .softDeleteItem(item.itemId) != 1) {
                                                            throw new IllegalStateException(
                                                                    "الصنف غير نشط بالفعل");
                                                        }
                                                        runOnUiThread(() -> {
                                                            showMessage("تم إلغاء تنشيط الصنف");
                                                            showInventoryManagement();
                                                            loadItemSuggestions("");
                                                        });
                                                    } catch (RuntimeException exception) {
                                                        showDatabaseError(
                                                                "تعذر إلغاء تنشيط الصنف", exception);
                                                    }
                                                }))
                                        .show();
                            }
                        })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showItemMovements(InventoryItem item) {
        // Every Room read and all aggregation stay on the database executor.
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
                List<StockMovement> movements =
                        database.inventoryDao().getMovementsForItem(item.itemId);
                StockMovementSummary summary =
                        StockMovementSummary.from(movements, item.quantityScaled);
                String unitName = item.baseUnitId == null ? null
                        : database.inventoryDao().getUnitName(item.baseUnitId);
                String resolvedUnit = unitName == null || unitName.trim().isEmpty()
                        ? "الوحدة الأساسية" : unitName;
                StringBuilder details = new StringBuilder();
                details.append("إجمالي الدخول: ")
                        .append(QuantityMath.fromScaled(summary.incomingScaled)
                                .stripTrailingZeros().toPlainString())
                        .append(" ").append(resolvedUnit)
                        .append("\nإجمالي الخروج: ")
                        .append(QuantityMath.fromScaled(summary.outgoingScaled)
                                .stripTrailingZeros().toPlainString())
                        .append(" ").append(resolvedUnit)
                        .append("\nالرصيد الحالي: ")
                        .append(QuantityMath.fromScaled(summary.currentBalanceScaled)
                                .stripTrailingZeros().toPlainString())
                        .append(" ").append(resolvedUnit)
                        .append("\nعدد الحركات: ").append(summary.movementCount)
                        .append("\n\n");
                if (movements.isEmpty()) {
                    details.append("لا توجد حركات مسجلة لهذا الصنف.");
                } else {
                    for (StockMovement movement : movements) {
                        long delta = StockMovementSummary.effectiveDelta(movement);
                        String direction = delta > 0 ? "دخول" : delta < 0 ? "خروج" : "بدون تغيير";
                        details.append(movement.date == null ? "دون تاريخ" : movement.date)
                                .append(" — ").append(stockMovementTypeLabel(movement.movementType))
                                .append("\n").append(direction).append(": ")
                                .append(QuantityMath.fromScaled(Math.abs(delta))
                                        .stripTrailingZeros().toPlainString())
                                .append(" ").append(resolvedUnit)
                                .append("\nمرجع: ")
                                .append(movement.referenceId == null ? "—" : movement.referenceId)
                                .append("\n\n");
                    }
                }
                String message = details.toString();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("حركة الصنف — " + item.itemName)
                            .setMessage(message)
                            .setPositiveButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showDatabaseError("تعذر قراءة حركة الصنف", exception);
                    }
                });
            }
        });
    }

    private static String stockMovementTypeLabel(String movementType) {
        if ("PURCHASE".equals(movementType)) return "شراء";
        if ("SALE".equals(movementType)) return "بيع";
        if ("SALE_RETURN".equals(movementType)) return "مرتجع بيع";
        if ("PURCHASE_RETURN".equals(movementType)) return "مرتجع شراء";
        if ("OPENING_STOCK".equals(movementType)) return "رصيد افتتاحي";
        if ("STOCK_ADJUSTMENT".equals(movementType)) return "تسوية جرد";
        if ("RETURN_REVERSAL".equals(movementType)) return "عكس مرتجع";
        return movementType == null ? "حركة مخزون" : movementType;
    }

    private void showStockAdjustmentDialog(InventoryItem item) {
        LinearLayout form = createForm();
        TextView instructions = new TextView(this);
        instructions.setText("الخطوات: 1) أعد العد الفعلي. 2) أدخل الكمية بالوحدة الأساسية. "
                + "3) اكتب سبب الفرق. 4) راجع ثم أكد. ستُسجل حركة مخزون وقيد مرحّل متوازن "
                + "وسجل تدقيق بعملة الصنف.");
        form.addView(instructions);
        EditText physical = addField(form, "الكمية الفعلية (تقبل الكسور)",
                QuantityMath.fromScaled(item.quantityScaled).stripTrailingZeros().toPlainString(), false);
        EditText cost = addField(form, "تكلفة الوحدة عند عدم وجود متوسط تكلفة",
                String.valueOf(item.purchasePriceAverage), false);
        EditText reason = addField(form, "سبب التسوية", "", false);
        new AlertDialog.Builder(this).setTitle("تسوية الجرد الفعلي — " + item.itemName)
                .setMessage("الرصيد المسجل: "
                        + QuantityMath.fromScaled(item.quantityScaled).stripTrailingZeros().toPlainString()
                        + "\\nالعملة: " + item.currencyCode
                        + "\\nلن يُعدل الرصيد مباشرة؛ ستُرحّل تسوية محاسبية ذرية.")
                .setView(form).setNegativeButton("إلغاء", null)
                .setPositiveButton("مراجعة وتأكيد", (dialog, which) -> {
                    final long target;
                    final long unitCost;
                    try {
                        target = QuantityMath.toScaled(parsePositiveOrZeroQuantity(
                                physical.getText().toString()));
                        unitCost = Long.parseLong(cost.getText().toString().trim());
                    } catch (RuntimeException exception) {
                        showMessage("تحقق من الكمية والتكلفة المدخلتين");
                        return;
                    }
                    String note = reason.getText().toString().trim();
                    if (note.isEmpty()) {
                        showMessage("سبب التسوية إلزامي");
                        return;
                    }
                    new AlertDialog.Builder(this).setTitle("تأكيد تسوية الجرد")
                            .setMessage("الرصيد الحالي: " + QuantityMath.fromScaled(item.quantityScaled)
                                    + "\\nالرصيد الفعلي: " + QuantityMath.fromScaled(target)
                                    + "\\nالعملة: " + item.currencyCode
                                    + "\\nالتصحيح اللاحق يكون بحركة عكسية موثقة، لا بالحذف.")
                            .setNegativeButton("مراجعة لاحقاً", null)
                            .setPositiveButton("اعتماد القيد والتسوية", (confirm, selected) ->
                                    databaseExecutor.execute(() -> {
                                        try {
                                            new StockAdjustmentService(database)
                                                    .adjustToPhysicalCount(item.itemId, target,
                                                            unitCost, note, UUID.randomUUID().toString());
                                            runOnUiThread(() -> {
                                                showMessage("تم ترحيل تسوية الجرد وتسجيل أثرها");
                                                showInventoryManagement();
                                                refreshDashboard();
                                            });
                                        } catch (RuntimeException exception) {
                                            showDatabaseError("تعذر ترحيل تسوية الجرد", exception);
                                        }
                                    })).show();
                }).show();
    }

    private static java.math.BigDecimal parsePositiveOrZeroQuantity(String raw) {
        try {
            java.math.BigDecimal value = new java.math.BigDecimal(raw.trim());
            if (value.signum() < 0 || value.scale() > 6) {
                throw new IllegalArgumentException();
            }
            return value;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("الكمية يجب أن تكون صفراً أو أكثر وبحد أقصى ست منازل عشرية");
        }
    }

    private void showItemBarcodes(InventoryItem item) {
        databaseExecutor.execute(() -> {
            try {
                List<ItemBarcode> barcodes = database.inventoryDao()
                        .getBarcodesForItem(item.itemId);
                runOnUiThread(() -> {
                    ArrayList<String> labels = new ArrayList<>();
                    if (item.barcode != null && !item.barcode.trim().isEmpty()) {
                        labels.add("الأساسي: " + item.barcode + " — مرتبط بالصنف");
                    }
                    for (ItemBarcode barcode : barcodes) {
                        labels.add(barcode.barcode + (barcode.isActive
                                ? " — نشط" : " — موقوف"));
                    }
                    AlertDialog.Builder builder = new AlertDialog.Builder(this)
                            .setTitle("باركودات " + item.itemName)
                            .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                                int offset = item.barcode == null || item.barcode.trim().isEmpty()
                                        ? 0 : 1;
                                if (which >= offset) {
                                    showItemBarcodeActions(item, barcodes.get(which - offset));
                                }
                            })
                            .setNegativeButton("إغلاق", null)
                            .setPositiveButton("إضافة باركود", (dialog, which) ->
                                    showAddItemBarcodeDialog(item));
                    if (labels.isEmpty()) {
                        builder.setMessage("لا توجد باركودات مسجلة لهذا الصنف.");
                    }
                    builder.show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل باركودات الصنف", exception);
            }
        });
    }

    private void showItemBarcodeActions(InventoryItem item, ItemBarcode barcode) {
        EditText reason = new EditText(this);
        reason.setHint("سبب " + (barcode.isActive ? "إيقاف" : "إعادة تفعيل") + " الباركود");
        new AlertDialog.Builder(this)
                .setTitle(barcode.barcode)
                .setView(reason)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton(barcode.isActive ? "إيقاف" : "إعادة تفعيل",
                        (dialog, which) -> databaseExecutor.execute(() -> {
                            try {
                                new InventoryCatalogService(database).setBarcodeActive(
                                        barcode.barcodeId, !barcode.isActive,
                                        reason.getText().toString());
                                runOnUiThread(() -> showItemBarcodes(item));
                            } catch (RuntimeException exception) {
                                showDatabaseError("تعذر تحديث حالة الباركود", exception);
                            }
                        })).show();
    }

    private void showAddItemBarcodeDialog(InventoryItem item) {
        LinearLayout form = createForm();
        EditText value = addField(form, "الباركود الإضافي", "", false);
        Button scan = new Button(this);
        scan.setText("مسح الباركود بالكاميرا");
        scan.setOnClickListener(view -> {
            activeBarcodeField = value;
            openBarcodeScanner();
        });
        form.addView(scan);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("إضافة باركود للصنف")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", null)
                .create();
        dialog.setOnDismissListener(ignored -> activeBarcodeField = null);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String barcode = value.getText().toString().trim();
                    if (barcode.isEmpty()) {
                        showMessage("امسح الباركود أو أدخله أولاً");
                        return;
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            new InventoryCatalogService(database).addBarcode(item.itemId, barcode);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showItemBarcodes(item);
                            });
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر إضافة الباركود", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private void showUnitConversionManagement(InventoryItem item) {
        databaseExecutor.execute(() -> {
            try {
                List<Unit> allUnits = database.inventoryDao().getAllUnits();
                ArrayList<Unit> selectable = new ArrayList<>();
                ArrayList<String> labels = new ArrayList<>();
                for (Unit unit : allUnits) {
                    if (unit.unitId == null || unit.unitId.equals(item.baseUnitId)) {
                        continue;
                    }
                    UnitConversion conversion = database.inventoryDao()
                            .getUnitConversionForManagement(item.itemId, unit.unitId);
                    selectable.add(unit);
                    String label = unit.unitName;
                    if (conversion != null) {
                        label += conversion.isActive ? " — معامل التحويل: "
                                + QuantityMath.fromScaled(conversion.baseUnitsPerUnitScaled)
                                .stripTrailingZeros().toPlainString() : " — موقوف (اضغط لإعادة التفعيل)";
                    } else {
                        label += " — غير مربوط";
                    }
                    labels.add(label);
                }
                runOnUiThread(() -> {
                    if (isFinishing()) {
                        return;
                    }
                    AlertDialog.Builder builder = new AlertDialog.Builder(this)
                            .setTitle("وحدات الصنف: " + item.itemName)
                            .setItems(labels.toArray(new String[0]),
                                    (dialog, which) -> showUnitConversionEditor(item,
                                            selectable.get(which)))
                            .setNegativeButton("إغلاق", null);
                    builder.setPositiveButton("إضافة وحدة مخصصة",
                            (dialog, which) -> showCustomUnitDialog(item));
                    if (selectable.isEmpty()) {
                        builder.setMessage("لا توجد وحدات إضافية؛ أضف وحدة مخصصة للمتابعة.");
                    }
                    builder.show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل وحدات الصنف", exception);
            }
        });
    }

    private void showCustomUnitDialog(InventoryItem item) {
        EditText input = new EditText(this);
        input.setHint("اسم الوحدة الجديدة");
        new AlertDialog.Builder(this).setTitle("إضافة وحدة قياس")
                .setView(input).setNegativeButton("إلغاء", null)
                .setPositiveButton("إضافة", (dialog, which) ->
                        databaseExecutor.execute(() -> {
                            try {
                                UnitCatalogService.addCustomUnit(database,
                                        input.getText().toString());
                                runOnUiThread(() -> showUnitConversionManagement(item));
                            } catch (RuntimeException exception) {
                                showDatabaseError("تعذر إضافة الوحدة", exception);
                            }
                        })).show();
    }

    private void showUnitConversionEditor(InventoryItem item, Unit unit) {
        databaseExecutor.execute(() -> {
            try {
                UnitConversion existing = database.inventoryDao()
                        .getUnitConversionForManagement(item.itemId, unit.unitId);
                StringBuilder history = new StringBuilder();
                if (existing != null) {
                    for (AppSetting record : new InventoryCatalogService(database)
                            .getUnitConversionHistory(existing.conversionId)) {
                        String[] parts = record.settingValue.split("\\|", 5);
                        history.append("\n• ").append(parts.length > 0 ? parts[0] : "?")
                                .append(" → ").append(parts.length > 1 ? parts[1] : "?")
                                .append(" | نشط: ").append(parts.length > 2 ? parts[2] : "?")
                                .append(" → ").append(parts.length > 3 ? parts[3] : "?")
                                .append(" | ").append(parts.length > 4 ? parts[4] : "");
                    }
                }
                String historyText = history.length() == 0
                        ? "لا يوجد سجل تغييرات سابق." : "سجل تغييرات المعامل:" + history;
                runOnUiThread(() -> {
                    EditText factor = new EditText(this);
                    factor.setHint("عدد " + item.itemName + " بوحدته الأساسية في 1 " + unit.unitName);
                    factor.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                            | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                    if (existing != null && existing.baseUnitsPerUnitScaled > 0) {
                        factor.setText(QuantityMath.fromScaled(existing.baseUnitsPerUnitScaled)
                                .stripTrailingZeros().toPlainString());
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("تحويل " + unit.unitName + " إلى " + item.itemName)
                            .setMessage("مثال: إذا كان الكرتون يحتوي 12 حبة، أدخل 12.\n" + historyText)
                            .setView(factor).setNegativeButton("إلغاء", null)
                            .setPositiveButton("حفظ التحويل", (dialog, which) ->
                                    databaseExecutor.execute(() -> {
                                        try {
                                            java.math.BigDecimal value = new java.math.BigDecimal(
                                                    factor.getText().toString().trim());
                                            long scaled = QuantityMath.toScaled(value);
                                            if (scaled <= 0) {
                                                throw new IllegalArgumentException(
                                                        "معامل التحويل يجب أن يكون موجباً");
                                            }
                                            InventoryCatalogService service =
                                                    new InventoryCatalogService(database);
                                            if (existing == null) {
                                                service.createUnitConversion(item.itemId,
                                                        unit.unitId, scaled, "إضافة معامل تحويل");
                                            } else {
                                                service.updateUnitConversion(item.itemId,
                                                        unit.unitId, scaled, true,
                                                        "تحديث معامل التحويل وإعادة تفعيله");
                                            }
                                            runOnUiThread(() -> {
                                                showMessage("تم حفظ معامل تحويل الوحدة");
                                                showUnitConversionManagement(item);
                                            });
                                        } catch (RuntimeException exception) {
                                            showDatabaseError("تعذر حفظ معامل التحويل", exception);
                                        }
                                    })).show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل معامل التحويل", exception);
            }
        });
    }

    private void showItemEditor(InventoryItem existing) {
        databaseExecutor.execute(() -> {
            try {
                UnitCatalogService.ensureStandardUnits(database);
                List<Unit> units = database.inventoryDao().getAllUnits();
                runOnUiThread(() -> showItemEditor(existing, units));
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر تحميل وحدات الأصناف", exception);
            }
        });
    }

    private void showItemEditor(InventoryItem existing, List<Unit> units) {
        if (units == null || units.isEmpty()) {
            showMessage("أضف وحدة قياس قبل إنشاء الصنف");
            return;
        }
        LinearLayout form = createForm();
        EditText name = addField(form, "اسم الصنف", existing == null ? "" : existing.itemName, false);
        EditText barcode = addField(form, "الباركود (اختياري)", existing == null
                ? "" : existing.barcode, false);
        activeBarcodeField = barcode;
        Button scanBarcode = new Button(this);
        scanBarcode.setText("مسح الباركود بالكاميرا");
        scanBarcode.setOnClickListener(view -> openBarcodeScanner());
        form.addView(scanBarcode);
        ArrayList<String> unitLabels = new ArrayList<>();
        ArrayList<String> unitIds = new ArrayList<>();
        int selectedUnitIndex = 0;
        for (int i = 0; i < units.size(); i++) {
            Unit unit = units.get(i);
            unitLabels.add(unit.unitName);
            unitIds.add(unit.unitId);
            if (existing != null && unit.unitId.equals(existing.baseUnitId)) {
                selectedUnitIndex = i;
            }
        }
        Spinner baseUnit = new Spinner(this);
        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, unitLabels);
        unitAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        baseUnit.setAdapter(unitAdapter);
        baseUnit.setSelection(selectedUnitIndex);
        if (existing != null) {
            baseUnit.setEnabled(false);
        }
        form.addView(baseUnit);
        EditText quantity = addField(form, existing == null
                ? "كمية الرصيد الافتتاحي بالوحدة الأساسية (يدعم الكسور)" : "الكمية الحالية",
                existing == null ? "0" : QuantityMath.fromScaled(existing.quantityScaled)
                        .stripTrailingZeros().toPlainString(), true);
        EditText unitCost = addField(form, existing == null
                ? "تكلفة الوحدة الافتتاحية (0 بلا رصيد)" : "متوسط تكلفة الوحدة",
                existing == null ? "0" : Long.toString(existing.purchasePriceAverage), true);
        if (existing != null) {
            quantity.setEnabled(false);
            unitCost.setEnabled(false);
        }
        EditText sellingPrice = addField(form, "سعر البيع للوحدة الأساسية", existing == null
                ? "" : Long.toString(existing.sellingPrice), true);
        EditText minStock = addField(form, "حد تنبيه إعادة الطلب (بالوحدة الأساسية؛ 0 للتعطيل)",
                existing == null ? "0" : Long.toString(existing.minStockAlert), true);
        Spinner currency = new Spinner(this);
        ArrayAdapter<String> currencyAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, MoneyCurrency.all());
        currencyAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        currency.setAdapter(currencyAdapter);
        if (existing != null && MoneyCurrency.SAR.equals(existing.currencyCode)) {
            currency.setSelection(1);
        }
        form.addView(currency);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "إضافة صنف" : "تعديل بيانات الصنف")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", null)
                .create();
        dialog.setOnDismissListener(ignored -> activeBarcodeField = null);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String itemName = name.getText().toString().trim();
                    String rawPrice = sellingPrice.getText().toString().trim();
                    long price;
                    java.math.BigDecimal initialQuantity;
                    long initialCost;
                    long minimumStock;
                    try {
                        price = Long.parseLong(rawPrice);
                        initialQuantity = new java.math.BigDecimal(
                                quantity.getText().toString().trim().isEmpty()
                                        ? "0" : quantity.getText().toString().trim());
                        if (initialQuantity.signum() < 0) {
                            throw new IllegalArgumentException("الكمية لا يمكن أن تكون سالبة");
                        }
                        QuantityMath.toScaled(initialQuantity);
                        initialCost = parseNonNegative(unitCost.getText().toString());
                        minimumStock = parseNonNegative(minStock.getText().toString());
                    } catch (NumberFormatException exception) {
                        showMessage("أدخل سعرًا وكمية وتكلفة صحيحة");
                        return;
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                        return;
                    }
                    if (itemName.isEmpty() || price <= 0) {
                        showMessage("اسم الصنف وسعر البيع الموجب مطلوبان");
                        return;
                    }
                    if ((initialQuantity.signum() == 0) != (initialCost == 0)) {
                        showMessage("أدخل كمية وتكلفة افتتاحيتين موجبتين معًا، أو اتركهما صفرًا");
                        return;
                    }
                    InventoryItem item = existing == null ? new InventoryItem() : existing;
                    if (existing == null) {
                        item.itemId = UUID.randomUUID().toString();
                        item.quantity = 0;
                        item.purchasePriceAverage = 0;
                        item.minStockAlert = 0;
                        item.category = "عام";
                        item.baseUnitId = unitIds.get(baseUnit.getSelectedItemPosition());
                    }
                    item.itemName = itemName;
                    item.barcode = barcode.getText().toString().trim();
                    if (item.barcode.isEmpty()) {
                        item.barcode = null;
                    }
                    item.sellingPrice = price;
                    item.minStockAlert = minimumStock;
                    item.currencyCode = currency.getSelectedItem().toString();
                    databaseExecutor.execute(() -> {
                        try {
                            SessionManager.require(database,
                                    SessionManager.Permission.MANAGE_INVENTORY);
                            if (existing == null) {
                                String fingerprint = item.itemName + "|" + item.barcode + "|"
                                        + initialQuantity.stripTrailingZeros().toPlainString() + "|"
                                        + initialCost + "|" + price + "|" + minimumStock
                                        + "|" + item.currencyCode + "|" + item.baseUnitId;
                                String operationKey = pendingKey("inventory-item", fingerprint);
                                new InventoryService(database).createItem(
                                        item, initialQuantity, initialCost, operationKey);
                                boolean keyCleared = clearPendingKey("inventory-item");
                                runOnUiThread(() -> {
                                    dialog.dismiss();
                                    showMessage(keyCleared ? "تم حفظ الصنف ورصيده في Room"
                                            : "تم الحفظ؛ احتُفظ بمفتاح منع التكرار لإعادة المحاولة");
                                    refreshDashboard();
                                    loadItemSuggestions("");
                                });
                            } else if (database.inventoryDao().updateItem(item) != 1) {
                                throw new IllegalStateException("لم يعد الصنف موجودًا");
                            } else {
                                runOnUiThread(() -> {
                                    dialog.dismiss();
                                    showMessage("تم حفظ بيانات الصنف في Room");
                                    refreshDashboard();
                                    loadItemSuggestions("");
                                });
                            }
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر حفظ الصنف", exception);
                        }
                    });
                }));
        dialog.show();
    }

    private void showOpeningStockDialog(InventoryItem item) {
        LinearLayout form = createForm();
        EditText quantity = addField(form, "كمية الرصيد الافتتاحي (بالوحدة الأساسية)", "", true);
        EditText unitCost = addField(form, "تكلفة الوحدة الأساسية", "", true);
        new AlertDialog.Builder(this)
                .setTitle("إثبات رصيد مخزون افتتاحي")
                .setMessage("ستُحفظ الكمية بدقة ست منازل عشرية، ويُسجل قيد افتتاحي متوازن.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("اعتماد", (dialog, which) -> {
                    try {
                        java.math.BigDecimal count = parsePositiveQuantity(
                                quantity.getText().toString());
                        long cost = Long.parseLong(unitCost.getText().toString().trim());
                        if (cost <= 0) throw new NumberFormatException();
                        String operationKey = UUID.randomUUID().toString();
                        databaseExecutor.execute(() -> {
                            try {
                                new InventoryService(database).postOpeningStock(
                                        item.itemId, count, cost, operationKey);
                                runOnUiThread(() -> {
                                    showMessage("تم حفظ حركة الرصيد الافتتاحي");
                                    refreshDashboard();
                                    loadItemSuggestions("");
                                    showInventoryManagement();
                                });
                            } catch (RuntimeException exception) {
                                showDatabaseError("لم يُحفظ رصيد المخزون", exception);
                            }
                        });
                    } catch (IllegalArgumentException exception) {
                        showMessage("أدخل كمية موجبة حتى ست منازل عشرية وتكلفة موجبة");
                    }
                })
                .show();
    }

    private void showPartnerTypePicker() {
        new AlertDialog.Builder(this)
                .setTitle("إدارة الشركاء")
                .setItems(new String[]{"العملاء", "الموردون"}, (dialog, which) ->
                        showPartners(which == 0 ? BusinessPartner.TYPE_CUSTOMER
                                : BusinessPartner.TYPE_SUPPLIER))
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showCreateUserDialog() {
        LinearLayout form = createForm();
        EditText username = addField(form, "اسم المستخدم", "", false);
        EditText pin = addField(form, "PIN (6 إلى 12 رقمًا)", "", true);
        Spinner role = new Spinner(this);
        String[] roleLabels = {"مدير", "محاسب", "أمين صندوق", "مبيعات", "مخزون"};
        String[] roleCodes = {AppUser.ROLE_MANAGER, AppUser.ROLE_ACCOUNTANT,
                AppUser.ROLE_CASHIER, AppUser.ROLE_SALES, AppUser.ROLE_INVENTORY};
        ArrayAdapter<String> roleAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, roleLabels);
        roleAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        role.setAdapter(roleAdapter);
        form.addView(role);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("إنشاء مستخدم موظف")
                .setMessage("اختر أقل دور يمنح الموظف صلاحيات عمله؛ المالك وحده يدير المستخدمين والنسخ الاحتياطية.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("إنشاء", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String staffUsername = username.getText().toString();
                    char[] staffPin = pin.getText().toString().toCharArray();
                    String staffRole = roleCodes[role.getSelectedItemPosition()];
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            String recoveryCode = new AuthService(database)
                                    .createStaffUser(staffUsername, staffPin, staffRole);
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                new AlertDialog.Builder(this)
                                        .setTitle("تم إنشاء المستخدم")
                                        .setMessage("سلّم المستخدم رمز الاستعادة واحفظه بأمان؛ "
                                                + "لن يُعرض مرة أخرى:\n\n" + recoveryCode)
                                        .setPositiveButton("موافق", null)
                                        .show();
                            });
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر إنشاء المستخدم", exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        } finally {
                            java.util.Arrays.fill(staffPin, '\0');
                        }
                    });
                }));
        dialog.show();
    }

    private void showPartners(String type) {
        EditText search = new EditText(this);
        search.setHint("البحث بالاسم");
        new AlertDialog.Builder(this)
                .setTitle(type.equals(BusinessPartner.TYPE_CUSTOMER) ? "بحث العملاء" : "بحث الموردين")
                .setView(search)
                .setNegativeButton("إغلاق", null)
                .setNeutralButton("عرض الكل", (dialog, which) -> loadPartners(type, ""))
                .setPositiveButton("بحث", (dialog, which) ->
                        loadPartners(type, search.getText().toString().trim()))
                .show();
    }

    private void loadPartners(String type, String query) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
                List<BusinessPartner> partners;
                if (query.isEmpty()) {
                    partners = type.equals(BusinessPartner.TYPE_CUSTOMER)
                            ? database.erpDao().getCustomers() : database.erpDao().getSuppliers();
                } else {
                    partners = type.equals(BusinessPartner.TYPE_CUSTOMER)
                            ? database.erpDao().searchCustomers(query)
                            : database.erpDao().searchSuppliers(query);
                }
                runOnUiThread(() -> {
                    if (isFinishing()) {
                        return;
                    }
                    String[] names = new String[partners.size()];
                    for (int i = 0; i < partners.size(); i++) {
                        BusinessPartner partner = partners.get(i);
                        names[i] = partner.name + " — " + partnerBalanceSummary(partner);
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(type.equals(BusinessPartner.TYPE_CUSTOMER)
                                    ? "العملاء — الرصيد حسب العملة" : "الموردون — الرصيد حسب العملة")
                            .setItems(names, (dialog, which) ->
                                    showPartnerActions(partners.get(which)))
                            .setPositiveButton("إضافة", (dialog, which) ->
                                    showPartnerEditor(type, null))
                            .setNegativeButton("إغلاق", null)
                            .show();
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر قراءة الشركاء", exception);
            }
        });
    }

    private String partnerBalanceSummary(BusinessPartner partner) {
        List<PartnerStatementRow> rows =
                database.erpDao().getPartnerStatementRows(partner.partnerId);
        java.util.Map<String, Long> balances = new java.util.LinkedHashMap<>();
        for (PartnerStatementRow row : rows) {
            long movement = BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                    ? row.debit - row.credit : row.credit - row.debit;
            balances.put(row.currencyCode, FinancialMath.add(
                    balances.containsKey(row.currencyCode) ? balances.get(row.currencyCode) : 0L,
                    movement));
        }
        if (balances.isEmpty()) return "لا توجد ذمم مرحلة";
        StringBuilder summary = new StringBuilder();
        for (java.util.Map.Entry<String, Long> entry : balances.entrySet()) {
            if (summary.length() > 0) summary.append(" | ");
            long amount = entry.getValue();
            summary.append(entry.getKey()).append(": ")
                    .append(Math.abs(amount)).append(amount >= 0
                            ? (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                    ? " عليه" : " له")
                            : (BusinessPartner.TYPE_CUSTOMER.equals(partner.type)
                                    ? " له" : " عليه"));
        }
        return summary.toString();
    }

    private void showPartnerActions(BusinessPartner partner) {
        boolean customer = BusinessPartner.TYPE_CUSTOMER.equals(partner.type);
        String[] actions = customer
                ? new String[]{"بيع بضاعة", "سند قبض", "كشف الحساب", "تعديل البيانات", "إلغاء التنشيط"}
                : new String[]{"سند صرف للمورد", "كشف الحساب", "تعديل البيانات", "إلغاء التنشيط"};
        new AlertDialog.Builder(this)
                .setTitle(partner.name)
                .setItems(actions, (dialog, which) -> {
                    if (customer && which == 0) {
                        showPartnerSale(partner);
                    } else if ((customer && which == 1) || (!customer && which == 0)) {
                        Intent intent = new Intent(this, AccountingOperationsActivity.class);
                        intent.putExtra("partnerId", partner.partnerId);
                        intent.putExtra("partnerType", partner.type);
                        intent.putExtra("openPayment", true);
                        startActivity(intent);
                    } else if ((customer && which == 2) || (!customer && which == 1)) {
                        startActivity(new Intent(this, PartnerStatementActivity.class)
                                .putExtra("partnerId", partner.partnerId));
                    } else {
                        int editIndex = customer ? 3 : 2;
                        if (which == editIndex) {
                            showPartnerEditor(partner.type, partner);
                        } else {
                            EditText reason = new EditText(this);
                            reason.setHint("سبب إيقاف العميل أو المورد");
                            new AlertDialog.Builder(this)
                                    .setMessage("سيُخفى الطرف من قوائم العمل اليومي مع الاحتفاظ بكل فواتيره وقيوده. "
                                            + "لا يمكن إيقافه إذا بقيت عليه أو له أرصدة مرحلة.")
                                    .setView(reason)
                                    .setNegativeButton("إلغاء", null)
                                    .setPositiveButton("إيقاف بأمان", (confirm, selected) ->
                                            databaseExecutor.execute(() -> {
                                                try {
                                                    new PartnerArchiveService(database).archivePartner(
                                                            partner.partnerId,
                                                            reason.getText().toString());
                                                    runOnUiThread(() -> {
                                                        showMessage("تم إيقاف الطرف مع حفظ تاريخه");
                                                        showPartners(partner.type);
                                                    });
                                                } catch (RuntimeException exception) {
                                                    showDatabaseError("تعذر إيقاف العميل أو المورد", exception);
                                                }
                                            }))
                                    .show();
                        }
                    }
                })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void showPartnerSale(BusinessPartner partner) {
        LinearLayout form = createForm();
        EditText paid = addField(form, "المبلغ المدفوع الآن (0 للبيع الآجل)", "0", true);
        new AlertDialog.Builder(this)
                .setTitle("بيع إلى " + partner.name)
                .setMessage("أضف الأصناف إلى سلة البيع أولاً، ثم اعتمد البيع لهذا العميل.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("اعتماد البيع", (dialog, which) -> {
                    try {
                        submitSale(parseNonNegative(paid.getText().toString()), partner.name, false);
                    } catch (IllegalArgumentException exception) {
                        showMessage(exception.getMessage());
                    }
                })
                .show();
    }

    private void showPartnerEditor(String type, BusinessPartner existing) {
        LinearLayout form = createForm();
        EditText name = addField(form, "الاسم", existing == null ? "" : existing.name, false);
        EditText phone = addField(form, "الهاتف", existing == null ? "" : existing.phone, false);
        partnerPhoneField = phone;
        Button choosePhone = new Button(this);
        choosePhone.setText("اختيار رقم من جهات الاتصال");
        choosePhone.setOnClickListener(view -> chooseContactPhone(phone));
        form.addView(choosePhone);
        EditText address = addField(form, "العنوان", existing == null ? "" : existing.address, false);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existing == null
                        ? (BusinessPartner.TYPE_CUSTOMER.equals(type)
                        ? "إضافة عميل" : "إضافة مورد")
                        : (BusinessPartner.TYPE_CUSTOMER.equals(type)
                        ? "تعديل بيانات العميل" : "تعديل بيانات المورد"))
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            if (partnerPhoneField == phone) {
                partnerPhoneField = null;
            }
        });
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String partnerName = name.getText().toString().trim();
                    if (partnerName.isEmpty()) {
                        showMessage("اسم الشريك مطلوب");
                        return;
                    }
                    BusinessPartner partner = existing == null ? new BusinessPartner() : existing;
                    if (existing == null) {
                        partner.partnerId = UUID.randomUUID().toString();
                        partner.type = type;
                        partner.createdAt = System.currentTimeMillis();
                    }
                    partner.name = partnerName;
                    partner.phone = phone.getText().toString().trim();
                    partner.address = address.getText().toString().trim();
                    databaseExecutor.execute(() -> {
                        try {
                            SessionManager.require(database,
                                    SessionManager.Permission.MANAGE_PARTNERS);
                            if (existing == null) {
                                database.erpDao().insertPartner(partner);
                            } else if (database.erpDao().updatePartner(partner) != 1) {
                                throw new IllegalStateException("لم يعد الشريك موجودًا");
                            }
                            runOnUiThread(() -> {
                                dialog.dismiss();
                                showMessage("تم حفظ الشريك في Room");
                            });
                        } catch (RuntimeException exception) {
                            showDatabaseError("تعذر حفظ الشريك", exception);
                        }
                    });
                }));
        dialog.show();
    }

    private void chooseContactPhone(EditText phoneField) {
        partnerPhoneField = phoneField;
        Intent pickPhone = new Intent(Intent.ACTION_PICK,
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI);
        try {
            contactPickerLauncher.launch(pickPhone);
        } catch (RuntimeException exception) {
            partnerPhoneField = null;
            showDatabaseError("تعذر فتح دليل جهات الاتصال", exception);
        }
    }

    private void openBarcodeScanner() {
        IntentIntegrator scanner = new IntentIntegrator(this);
        scanner.setDesiredBarcodeFormats(IntentIntegrator.ONE_D_CODE_TYPES);
        scanner.setPrompt("وجّه الكاميرا نحو باركود الصنف");
        scanner.setBeepEnabled(false);
        scanner.setOrientationLocked(true);
        try {
            barcodeScannerLauncher.launch(scanner.createScanIntent());
        } catch (RuntimeException exception) {
            showDatabaseError("تعذر تشغيل ماسح الباركود", exception);
        }
    }

    private void loadItemByBarcode(String barcodeValue) {
        final long requestGeneration = ++barcodeLookupGeneration;
        databaseExecutor.execute(() -> {
            try {
                InventoryItem item = database.inventoryDao().getItemByBarcode(barcodeValue);
                runOnUiThread(() -> {
                    if (requestGeneration != barcodeLookupGeneration) return;
                    if (item == null) {
                        selectedItem = null;
                        autoAddScannedItem = false;
                        showMessage("لا يوجد صنف نشط بهذا الباركود");
                    } else {
                        settingScannedBarcode = true;
                        itemSearch.setText(item.itemName);
                        settingScannedBarcode = false;
                        selectedItem = item;
                        loadSaleUnits(item);
                        itemSearch.dismissDropDown();
                    }
                });
            } catch (RuntimeException exception) {
                runOnUiThread(() -> {
                    if (requestGeneration == barcodeLookupGeneration) {
                        autoAddScannedItem = false;
                        showDatabaseError("تعذر البحث عن الباركود في Room", exception);
                    }
                });
            }
        });
    }

    private void showSalesHistory() {
        EditText search = new EditText(this);
        search.setHint("رقم الفاتورة أو اسم العميل");
        new AlertDialog.Builder(this)
                .setTitle("البحث عن الفواتير")
                .setView(search)
                .setNegativeButton("إغلاق", null)
                .setNeutralButton("آخر 100", (dialog, which) -> loadSalesHistory(null))
                .setPositiveButton("بحث", (dialog, which) ->
                        loadSalesHistory(search.getText().toString().trim()))
                .show();
    }

    private void loadSalesHistory(String query) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database,
                        SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                List<Invoice> invoices = query == null ? database.erpDao().getRecentSales()
                        : database.erpDao().searchSales(query);
                runOnUiThread(() -> showInvoiceList(invoices));
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر البحث عن الفواتير", exception);
            }
        });
    }

    private void showInvoiceList(List<Invoice> invoices) {
        if (isFinishing()) {
            return;
        }
        if (invoices.isEmpty()) {
            showMessage("لا توجد فواتير مطابقة");
            return;
        }
        String[] rows = new String[invoices.size()];
        for (int i = 0; i < invoices.size(); i++) {
            Invoice invoice = invoices.get(i);
            rows[i] = invoice.type + " — " + invoice.total + " " + invoice.currencyCode
                    + " — " + invoice.status;
        }
        new AlertDialog.Builder(this)
                .setTitle("الفواتير المرحلة")
                .setItems(rows, (dialog, which) -> showInvoiceDetails(invoices.get(which)))
                .setPositiveButton("إغلاق", null)
                .show();
    }

    private void showInvoiceDetails(Invoice invoice) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database,
                        SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                List<InvoiceLine> lines = database.erpDao().getInvoiceLines(invoice.invoiceId);
                StringBuilder details = new StringBuilder()
                        .append("رقم الفاتورة: ").append(invoice.invoiceId)
                        .append("\nالحالة: ").append(invoice.status)
                        .append("\nالإجمالي: ").append(invoice.total).append(' ')
                        .append(invoice.currencyCode)
                        .append("\nالمدفوع: ").append(invoice.paid).append('\n');
                for (InvoiceLine line : lines) {
                    InventoryItem item = database.inventoryDao().getItem(line.itemId);
                    details.append("\n").append(item == null ? line.itemId : item.itemName)
                            .append(" × ").append(line.quantity)
                            .append(" — ").append(line.lineTotal);
                }
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        new AlertDialog.Builder(this)
                                .setTitle("تفاصيل الفاتورة")
                                .setMessage(details.toString())
                                .setPositiveButton("إغلاق", null)
                                .show();
                    }
                });
            } catch (RuntimeException exception) {
                showDatabaseError("تعذر قراءة تفاصيل الفاتورة", exception);
            }
        });
    }

    private void showRoomBackupMenu() {
        new AlertDialog.Builder(this)
                .setTitle("نسخة Room مشفرة")
                .setItems(new String[]{"إنشاء نسخة مشفرة على الجهاز",
                                "استعادة نسخة من ملف"},
                        (dialog, which) -> {
                            if (which == 0) {
                                requestRoomBackupPassword();
                            } else {
                                requestRoomBackupImport();
                            }
                        })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void requestRoomBackupImport() {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_BACKUPS);
                runOnUiThread(() -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/octet-stream");
                    importRoomBackupLauncher.launch(intent);
                });
            } catch (RuntimeException exception) {
                showDatabaseError("لا تملك صلاحية الاستعادة", exception);
            }
        });
    }

    private void requestRoomBackupPassword() {
        LinearLayout form = createForm();
        EditText password = addField(form, "كلمة مرور قوية (12 حرفًا على الأقل)", "", false);
        EditText confirm = addField(form, "تأكيد كلمة المرور", "", false);
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        confirm.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("تشفير نسخة Room")
                .setMessage("احفظ كلمة المرور خارج الهاتف. لا يمكن استعادة الأرشيف دونها.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("إنشاء النسخة", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    char[] first = password.getText().toString().toCharArray();
                    char[] second = confirm.getText().toString().toCharArray();
                    if (first.length < 12 || !java.util.Arrays.equals(first, second)) {
                        java.util.Arrays.fill(first, '\0');
                        java.util.Arrays.fill(second, '\0');
                        showMessage(first.length < 12
                                ? "كلمة المرور يجب ألا تقل عن 12 حرفًا"
                                : "كلمتا المرور غير متطابقتين");
                        return;
                    }
                    dialog.dismiss();
                    password.setText("");
                    confirm.setText("");
                    java.util.Arrays.fill(second, '\0');
                    createRoomBackup(first);
                }));
        dialog.show();
    }

    private void createRoomBackup(char[] password) {
        databaseExecutor.execute(() -> {
            RoomBackupManager.BackupResult backup = null;
            Exception failure = null;
            Exception reopenFailure = null;
            java.io.File backupFile = null;
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_BACKUPS);
                java.io.File directory = localRoomBackupDirectory();
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("تعذر إنشاء مجلد النسخ المحلي");
                }
                backupFile = new java.io.File(directory,
                        "mohasabat_room_" + System.currentTimeMillis() + ".mbak");
                try (FileOutputStream output = new FileOutputStream(backupFile)) {
                    backup = RoomBackupManager.createEncryptedBackup(
                            getApplicationContext(), database, output, password);
                }
            } catch (IOException | RuntimeException exception) {
                failure = exception;
            } finally {
                java.util.Arrays.fill(password, '\0');
                if (failure != null && backupFile != null && backupFile.exists()
                        && !backupFile.delete()) {
                    failure.addSuppressed(new IOException("تعذر حذف ملف النسخة غير المكتملة"));
                }
                if (!database.isOpen()) {
                    try {
                        database = AppDatabase.open(getApplicationContext());
                    } catch (RuntimeException exception) {
                        reopenFailure = exception;
                    }
                }
            }
            RoomBackupManager.BackupResult completedBackup = backup;
            Exception operationFailure = failure;
            Exception databaseFailure = reopenFailure;
            java.io.File savedBackupFile = backupFile;
            runOnUiThread(() -> {
                if (operationFailure != null) {
                    showDatabaseError("تعذر إنشاء النسخة المشفرة", operationFailure);
                    if (databaseFailure != null) {
                        showDatabaseError("تعذر إعادة فتح Room بعد النسخ", databaseFailure);
                    }
                } else {
                    String message = "اكتملت النسخة المشفرة. SHA-256 للأرشيف:\n"
                            + completedBackup.archiveSha256
                            + "\n\nالمسار المحلي: " + savedBackupFile.getAbsolutePath()
                            + "\nلم تُرسل النسخة إلى خدمة سحابية.";
                    if (databaseFailure != null) {
                        message += "\nتعذر إعادة فتح قاعدة التطبيق؛ أعد تشغيل التطبيق "
                                + "ولا تحذف النسخة أو القاعدة الأصلية.";
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("اكتمل النسخ المحلي")
                            .setMessage(message)
                            .setPositiveButton("موافق", null)
                            .show();
                }
            });
        });
    }

    private java.io.File localRoomBackupDirectory() {
        java.io.File documents = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        java.io.File base = documents == null ? getFilesDir() : documents;
        return new java.io.File(base, "room-backups");
    }

    private void requestRoomBackupRestore(Uri uri) {
        LinearLayout form = createForm();
        EditText password = addField(form, "كلمة مرور النسخة", "", false);
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("فك تشفير النسخة")
                .setMessage("يُفحص الأرشيف في قاعدة مؤقتة أولًا؛ لن تُستبدل البيانات الآن.")
                .setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("فحص", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    char[] passphrase = password.getText().toString().toCharArray();
                    if (passphrase.length < 12) {
                        java.util.Arrays.fill(passphrase, '\0');
                        showMessage("كلمة المرور يجب ألا تقل عن 12 حرفًا");
                        return;
                    }
                    dialog.dismiss();
                    password.setText("");
                    inspectRoomBackup(uri, passphrase);
                }));
        dialog.show();
    }

    private void inspectRoomBackup(Uri uri, char[] password) {
        databaseExecutor.execute(() -> {
            RoomBackupManager.RestoreCandidate candidate = null;
            try {
                InputStream input = getContentResolver().openInputStream(uri);
                if (input == null) {
                    throw new IOException("تعذر قراءة ملف النسخة");
                }
                candidate = RoomBackupManager.inspectEncryptedBackup(
                        getApplicationContext(), input, password);
            } catch (IOException | RuntimeException exception) {
                java.util.Arrays.fill(password, '\0');
                showDatabaseError("فشل فحص النسخة؛ لم تتغير قاعدة التطبيق", exception);
                return;
            }
            java.util.Arrays.fill(password, '\0');
            RoomBackupManager.RestoreCandidate inspected = candidate;
            databaseExecutor.execute(() -> {
                try {
                    long currentLatest = latestLocalDatabaseChangeTime();
                    long currentInvoices = countCurrentRows("invoices");
                    long currentItems = countCurrentRows("inventory_items");
                    long currentJournal = countCurrentRows("journal_entries");
                    runOnUiThread(() -> showRestorePreview(
                            inspected, currentLatest, currentInvoices, currentItems,
                            currentJournal));
                } catch (RuntimeException exception) {
                    inspected.close();
                    showDatabaseError("تعذر مقارنة النسخة ببيانات الجهاز", exception);
                }
            });
        });
    }

    private void showRestorePreview(RoomBackupManager.RestoreCandidate candidate,
                                    long currentLatest, long currentInvoices,
                                    long currentItems, long currentJournal) {
        if (isFinishing()) {
            candidate.close();
            return;
        }
        java.text.DateFormat dateFormat = java.text.DateFormat.getDateTimeInstance();
        boolean older = candidate.createdAt < currentLatest;
        String details = "تاريخ النسخة: " + dateFormat.format(
                new java.util.Date(candidate.createdAt))
                + "\nإصدار التطبيق: " + candidate.appVersion
                + "\nإصدار Room: " + candidate.databaseVersion
                + "\nالفواتير: " + candidate.tableCounts.get("invoices")
                + "، الأصناف: " + candidate.tableCounts.get("inventory_items")
                + "، القيود: " + candidate.tableCounts.get("journal_entries")
                + "، سندات الدفع: " + candidate.tableCounts.get("payments")
                + "\nالبيانات الحالية على الجهاز — الفواتير: " + currentInvoices
                + "، الأصناف: " + currentItems + "، القيود: " + currentJournal
                + (older ? "\n\nتحذير: تاريخ النسخة أقدم من آخر تعديل محلي مرصود؛ "
                        + "قد تحتوي النسخة الحالية على بيانات أحدث." : "")
                + "\n\nستُحفظ قاعدة الجهاز الحالية بملف رجوع ولن تُحذف. "
                + "لن تُعتمد الاستعادة إلا بعد موافقتك الصريحة.";
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("معاينة نسخة صالحة")
                .setMessage(details)
                .setNegativeButton("إلغاء", (ignored, which) -> candidate.close())
                .setPositiveButton("استعادة بعد الموافقة", null)
                .create();
        dialog.setOnCancelListener(ignored -> candidate.close());
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    databaseExecutor.execute(() -> {
                        try {
                            RoomBackupManager.RestoreResult result = RoomBackupManager.restore(
                                    getApplicationContext(), database, candidate);
                            database = result.database;
                            SessionManager.clear();
                            runOnUiThread(() -> new AlertDialog.Builder(this)
                                    .setTitle("اكتملت الاستعادة")
                                    .setMessage("تم فحص سلامة SQLite والعلاقات وعدد السجلات "
                                            + "وتوازن القيود وأرصدة الصندوق قبل اعتماد النسخة. "
                                            + "حُفظت القاعدة السابقة في "
                                            + result.preservedDatabase.getName()
                                            + ". سجّل الدخول مجددًا.")
                                    .setCancelable(false)
                                    .setPositiveButton("تسجيل الدخول", (alert, which) -> {
                                        startActivity(new Intent(this, LoginActivity.class));
                                        finish();
                                    })
                                    .show());
                        } catch (IOException | RuntimeException exception) {
                            if (database != null && !database.isOpen()) {
                                try {
                                    java.io.File databaseFile = getDatabasePath(
                                            AppDatabase.DATABASE_NAME);
                                    if (!databaseFile.isFile() || databaseFile.length() == 0) {
                                        throw new IllegalStateException("لم تُعثر على قاعدة Room "
                                                + "صالحة بعد تعذر الاستعادة؛ لن تُنشأ قاعدة فارغة");
                                    }
                                    database = AppDatabase.open(getApplicationContext());
                                } catch (RuntimeException reopenException) {
                                    exception.addSuppressed(reopenException);
                                }
                            }
                            candidate.close();
                            showDatabaseError("فشلت الاستعادة؛ لم يُعتمد الملف دون تحقق",
                                    exception);
                            runOnUiThread(() -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                                    .setEnabled(true));
                        }
                    });
                }));
        dialog.show();
    }

    private long latestLocalDatabaseChangeTime() {
        long latest = 0;
        java.io.File databaseFile = getDatabasePath(AppDatabase.DATABASE_NAME);
        for (java.io.File file : new java.io.File[]{databaseFile,
                new java.io.File(databaseFile.getPath() + "-wal"),
                new java.io.File(databaseFile.getPath() + "-shm")}) {
            if (file.exists()) {
                latest = Math.max(latest, file.lastModified());
            }
        }
        return latest;
    }

    private long countCurrentRows(String table) {
        if (!java.util.Arrays.asList("invoices", "inventory_items", "journal_entries")
                .contains(table)) {
            throw new IllegalArgumentException("جدول غير مسموح");
        }
        android.database.Cursor cursor = database.getOpenHelper().getReadableDatabase()
                .query("SELECT COUNT(*) FROM `" + table + "`");
        try {
            if (!cursor.moveToFirst()) {
                throw new IllegalStateException("تعذر قراءة عدد السجلات");
            }
            return cursor.getLong(0);
        } finally {
            cursor.close();
        }
    }

    private void requestLegacyImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        importFileLauncher.launch(intent);
    }

    private void importLegacyBackup(Uri uri) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_BACKUPS);
                String json = readDocument(uri);
                LegacyBackupImporter.ImportResult result =
                        LegacyBackupImporter.importJson(database, json);
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        new AlertDialog.Builder(this)
                                .setTitle("تم حفظ الأرشيف القديم في Room")
                                .setMessage(result.summary()
                                        + "\n\nحُفظت السجلات القديمة كأرشيف للمراجعة؛ لم تُحوّل "
                                        + "تلقائيًا إلى قيود تشغيلية أو مخزون متاح للبيع.")
                                .setPositiveButton("موافق", null)
                                .show();
                    }
                });
            } catch (IOException | RuntimeException exception) {
                showDatabaseError("فشل استيراد الأرشيف؛ لم يُحذف الملف الأصلي", exception);
            }
        });
    }

    private String readDocument(Uri uri) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) {
                throw new IOException("تعذر فتح الملف المحدد");
            }
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BACKUP_BYTES) {
                    throw new IOException("حجم ملف الاستيراد يتجاوز 20 ميغابايت");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void requestLegacyExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "mohasabat_bagalati_legacy_archive.json");
        exportFileLauncher.launch(intent);
    }

    private void exportLegacyBackup(Uri uri) {
        databaseExecutor.execute(() -> {
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_BACKUPS);
                String json = LegacyBackupExporter.exportJson(database);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) {
                        throw new IOException("تعذر إنشاء ملف التصدير");
                    }
                    output.write(json.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                }
                runOnUiThread(() -> showMessage("تم تصدير الأرشيف المحفوظ إلى الملف المحدد"));
            } catch (IOException | RuntimeException exception) {
                showDatabaseError("فشل تصدير الأرشيف", exception);
            }
        });
    }

    private LinearLayout createForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, padding / 2, padding, 0);
        return form;
    }

    private EditText addField(LinearLayout form, String hint, String value, boolean numeric) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setText(value == null ? "" : value);
        field.setInputType(numeric ? android.text.InputType.TYPE_CLASS_NUMBER
                : android.text.InputType.TYPE_CLASS_TEXT);
        form.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private String pendingKey(String operation, String fingerprint) {
        SharedPreferences preferences = getSharedPreferences(
                "pending_operation_" + operation, MODE_PRIVATE);
        String oldFingerprint = preferences.getString("fingerprint", null);
        String oldKey = preferences.getString("operation_key", null);
        if (fingerprint.equals(oldFingerprint) && oldKey != null && !oldKey.isEmpty()) {
            return oldKey;
        }
        String operationKey = UUID.randomUUID().toString();
        if (!preferences.edit().putString("fingerprint", fingerprint)
                .putString("operation_key", operationKey).commit()) {
            throw new IllegalStateException("تعذر حفظ مفتاح إعادة المحاولة");
        }
        return operationKey;
    }

    private boolean clearPendingKey(String operation) {
        return getSharedPreferences("pending_operation_" + operation, MODE_PRIVATE)
                .edit().clear().commit();
    }


    private java.math.BigDecimal parsePositiveQuantity(String raw) {
        try {
            java.math.BigDecimal value = new java.math.BigDecimal(raw.trim().replace(',', '.'));
            if (value.signum() <= 0) throw new NumberFormatException();
            QuantityMath.toScaled(value);
            return value;
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new IllegalArgumentException("أدخل كمية موجبة بحد أقصى ست منازل عشرية");
        }
    }

    private String selectedSaleUnitId() {
        int position = saleUnitInput == null ? -1 : saleUnitInput.getSelectedItemPosition();
        return position >= 0 && position < saleUnitIds.size() ? saleUnitIds.get(position) : null;
    }

    private String selectedSaleUnitName() {
        Object value = saleUnitInput == null ? null : saleUnitInput.getSelectedItem();
        return value == null ? "الوحدة الأساسية" : value.toString();
    }

    private void loadSaleUnits(InventoryItem item) {
        if (item == null) return;
        final long expectedGeneration = barcodeLookupGeneration;
        databaseExecutor.execute(() -> {
            try {
                List<String> ids = new ArrayList<>();
                List<String> names = new ArrayList<>();
                ids.add(item.baseUnitId);
                String baseName = item.baseUnitId == null ? null
                        : database.inventoryDao().getUnitName(item.baseUnitId);
                names.add(baseName == null ? "الوحدة الأساسية" : baseName);
                for (UnitConversion conversion : database.inventoryDao()
                        .getActiveUnitConversions(item.itemId)) {
                    String name = database.inventoryDao().getUnitName(conversion.unitId);
                    if (name != null) {
                        ids.add(conversion.unitId);
                        names.add(name);
                    }
                }
                runOnUiThread(() -> {
                    if (expectedGeneration != barcodeLookupGeneration
                            || selectedItem == null || !selectedItem.itemId.equals(item.itemId)) {
                        if (expectedGeneration == barcodeLookupGeneration) {
                            autoAddScannedItem = false;
                        }
                        return;
                    }
                    saleUnitIds.clear();
                    saleUnitIds.addAll(ids);
                    saleUnitAdapter.clear();
                    saleUnitAdapter.addAll(names);
                    saleUnitAdapter.notifyDataSetChanged();
                    saleUnitInput.setSelection(0);
                    if (autoAddScannedItem) {
                        autoAddScannedItem = false;
                        quantityInput.setText("1");
                        addSelectedItemToSaleCart();
                        showMessage("أُضيف الصنف الممسوح إلى فاتورة البيع المباشر. اضغط على قائمة الفاتورة لتعديل الكمية أو حذف الصنف.");
                    }
                });
            } catch (RuntimeException exception) {
                runOnUiThread(() -> {
                    if (expectedGeneration == barcodeLookupGeneration) {
                        autoAddScannedItem = false;
                        showDatabaseError("تعذر تحميل وحدات الصنف الممسوح", exception);
                    }
                });
            }
        });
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
        try {
            long value = Long.parseLong(raw.trim());
            if (value < 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("أدخل عددًا صحيحًا غير سالب");
        }
    }

    private void showDatabaseError(String action, Exception exception) {
        String reason = exception.getMessage();
        runOnUiThread(() -> showMessage(action + ": "
                + (reason == null || reason.trim().isEmpty() ? "خطأ قاعدة بيانات" : reason)));
    }

    private void showMessage(String message) {
        if (!isFinishing()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (database != null) {
            databaseExecutor.execute(database::close);
        }
        databaseExecutor.shutdown();
    }
}
