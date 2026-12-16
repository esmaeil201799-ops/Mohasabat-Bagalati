package com.esmaeil.groceryapp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Persisted sale drafts using the existing app_settings table. */
public final class PendingSaleService {
    private static final String PREFIX = "pending_sale:";
    private final AppDatabase database;
    public PendingSaleService(AppDatabase database) { this.database = database; }

    public String saveDraft(String draftId, String title, String currencyCode,
                            List<SaleService.SaleLine> lines) {
        SessionManager.require(database, SessionManager.Permission.POST_SALE);
        MoneyCurrency.requireSupported(currencyCode);
        if (title == null || title.trim().isEmpty() || lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("اسم الفاتورة والأصناف مطلوبة لحفظ المسودة");
        }
        String id = draftId == null || draftId.trim().isEmpty()
                ? UUID.randomUUID().toString() : draftId;
        try {
            JSONObject root = new JSONObject();
            root.put("id", id);
            root.put("title", title.trim());
            root.put("currencyCode", currencyCode);
            root.put("updatedAt", System.currentTimeMillis());
            JSONArray items = new JSONArray();
            for (SaleService.SaleLine line : lines) {
                if (line == null || line.itemId == null || line.quantityScaled <= 0) {
                    throw new IllegalArgumentException("سطر الفاتورة المعلقة غير صالح");
                }
                JSONObject item = new JSONObject();
                item.put("itemId", line.itemId);
                item.put("quantityScaled", line.quantityScaled);
                item.put("selectedUnitId", line.selectedUnitId);
                items.put(item);
            }
            root.put("lines", items);
            database.runInTransaction(() -> database.erpDao().putSetting(PREFIX + id, root.toString()));
            return id;
        } catch (JSONException exception) {
            throw new IllegalStateException("تعذر تجهيز بيانات الفاتورة المعلقة", exception);
        }
    }

    public List<PendingSaleDraft> getDrafts() {
        SessionManager.require(database, SessionManager.Permission.POST_SALE);
        List<PendingSaleDraft> result = new ArrayList<>();
        for (AppSetting setting : database.erpDao().getSettingsByPrefix(PREFIX)) {
            try { result.add(parse(setting.settingValue)); }
            catch (JSONException | RuntimeException invalid) {
                throw new IllegalStateException("مسودة تالفة محفوظة دون حذف تلقائي: " + setting.settingKey, invalid);
            }
        }
        Collections.sort(result, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return result;
    }

    public PendingSaleDraft loadDraft(String draftId) {
        SessionManager.require(database, SessionManager.Permission.POST_SALE);
        String value = database.erpDao().getSetting(PREFIX + draftId);
        if (value == null) throw new IllegalArgumentException("الفاتورة المعلقة غير موجودة");
        try { return parse(value); }
        catch (JSONException error) { throw new IllegalStateException("تعذر قراءة المسودة دون حذفها", error); }
    }

    public void deleteDraft(String draftId) {
        SessionManager.require(database, SessionManager.Permission.POST_SALE);
        if (draftId != null && !draftId.trim().isEmpty()) {
            database.runInTransaction(() -> database.erpDao().deleteSetting(PREFIX + draftId));
        }
    }

    private static PendingSaleDraft parse(String value) throws JSONException {
        JSONObject root = new JSONObject(value);
        JSONArray array = root.getJSONArray("lines");
        List<SaleService.SaleLine> lines = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.getJSONObject(i);
            lines.add(new SaleService.SaleLine(item.getString("itemId"),
                    QuantityMath.fromScaled(item.getLong("quantityScaled")),
                    item.isNull("selectedUnitId") ? null : item.getString("selectedUnitId")));
        }
        return new PendingSaleDraft(root.getString("id"), root.getString("title"),
                root.getString("currencyCode"), root.getLong("updatedAt"), lines);
    }

    public static final class PendingSaleDraft {
        public final String draftId, title, currencyCode;
        public final long updatedAt;
        public final List<SaleService.SaleLine> lines;
        private PendingSaleDraft(String id, String title, String currency, long updatedAt,
                                 List<SaleService.SaleLine> lines) {
            this.draftId = id; this.title = title; this.currencyCode = currency;
            this.updatedAt = updatedAt; this.lines = lines;
        }
    }
}
