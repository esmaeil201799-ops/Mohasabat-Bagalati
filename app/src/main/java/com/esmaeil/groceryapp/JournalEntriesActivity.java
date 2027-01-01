package com.esmaeil.groceryapp;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only journal register. It never edits or posts accounting entries. */
public final class JournalEntriesActivity extends AppCompatActivity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<JournalEntry> entries = new ArrayList<>();
    private final List<String> statuses = new ArrayList<>();
    private LinearLayout rows;
    private Spinner filter;
    private TextView message;
    private AppDatabase database;
    private volatile boolean destroyed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!SessionManager.hasSession()) { finish(); return; }
        buildScreen();
        executor.execute(() -> {
            AppDatabase opened = null;
            try {
                opened = AppDatabase.open(getApplicationContext());
                SessionManager.require(opened, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
                if (destroyed) { opened.close(); return; }
                database = opened;
                List<JournalEntry> loaded = opened.accountDao().getJournalEntriesForReview();
                List<String> loadedStatuses = new ArrayList<>();
                for (JournalEntry entry : loaded) {
                    if (!entry.isPosted) {
                        loadedStatuses.add("DRAFT");
                    } else if (opened.accountDao().isJournalEntryReversed(entry.entryId) == 1) {
                        loadedStatuses.add("REVERSED");
                    } else if (containsReversalMarker(entry.sourceType)
                            || containsReversalMarker(entry.referenceType)) {
                        loadedStatuses.add("REVERSAL");
                    } else {
                        loadedStatuses.add("POSTED");
                    }
                }
                if (!destroyed) runOnUiThread(() -> {
                    if (destroyed || isFinishing() || isDestroyed()) return;
                    entries.clear(); entries.addAll(loaded);
                    statuses.clear(); statuses.addAll(loadedStatuses);
                    render();
                });
            } catch (RuntimeException error) {
                if (opened != null && database != opened) {
                    try { opened.close(); } catch (RuntimeException ignored) { }
                }
                if (!destroyed) runOnUiThread(() -> {
                    if (!destroyed && !isFinishing() && !isDestroyed())
                        message.setText("تعذر تحميل سجل القيود: " + safeMessage(error));
                });
            }
        });
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.ui_background));
        scroll.setFillViewport(true);
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = dp(16); content.setPadding(p,p,p,p);
        TextView title = text("سجل القيود المحاسبية", 22, true);
        content.addView(title);
        TextView note = text("عرض فقط — لا يتم تعديل القيود أو ترحيلها من هذه الشاشة. تُعرض القيود المرحلة والمسودات وقيود العكس المسجلة.",14,false);
        content.addView(note);
        filter = new Spinner(this);
        filter.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"كل القيود","مرحّل","معكوس","مسودة","قيد عكس"}));
        content.addView(filter);
        message = text("جارٍ تحميل القيود…",14,false);
        content.addView(message);
        rows = new LinearLayout(this); rows.setOrientation(LinearLayout.VERTICAL);
        content.addView(rows);
        filter.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) { render(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        scroll.addView(content); setContentView(scroll);
    }

    private void render() {
        if (rows == null) return;
        rows.removeAllViews();
        int selected = filter.getSelectedItemPosition(), count = 0;
        for (int i=0;i<entries.size();i++) {
            JournalEntry entry=entries.get(i); String status=statuses.get(i);
            if (selected==1 && !"POSTED".equals(status)) continue;
            if (selected==2 && !"REVERSED".equals(status)) continue;
            if (selected==3 && !"DRAFT".equals(status)) continue;
            if (selected==4 && !"REVERSAL".equals(status)) continue;
            count++;
            String label = "POSTED".equals(status) ? "مرحّل"
                    : "REVERSED".equals(status) ? "معكوس"
                    : "DRAFT".equals(status) ? "مسودة" : "قيد عكس مرحّل";
            TextView card=text(label+"\n"+(entry.date==null?"—":entry.date)
                    +"\n"+(entry.description==null?"قيد محاسبي":entry.description)
                    +"\nمدين: "+entry.totalDebit+" | دائن: "+entry.totalCredit
                    +"\nالمصدر: "+(entry.sourceType==null?entry.referenceType:entry.sourceType)
                    +" / "+(entry.sourceId==null?entry.referenceId:entry.sourceId),14,true);
            card.setBackgroundResource(R.drawable.bg_ui_card); card.setPadding(dp(12),dp(10),dp(12),dp(10));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin=dp(7); rows.addView(card,lp);
            card.setOnClickListener(v -> {
                String type=entry.sourceType==null?entry.referenceType:entry.sourceType;
                String id=entry.sourceId==null?entry.referenceId:entry.sourceId;
                if(type!=null && id!=null) {
                    Intent intent=new Intent(this,SourceDocumentActivity.class);
                    intent.putExtra("sourceType",type); intent.putExtra("sourceId",id);
                    startActivity(intent);
                }
            });
        }
        message.setText("القيود المعروضة: "+count+" — الحد الأقصى للتحميل 500 قيد.");
        if(count==0) rows.addView(text("لا توجد قيود ضمن هذا التصنيف.",14,false));
    }

    private static boolean containsReversalMarker(String value) {
        return value!=null && value.toUpperCase(java.util.Locale.ROOT).contains("REVERSAL");
    }
    private TextView text(String value,int size,boolean bold) {
        TextView v=new TextView(this); v.setText(value); v.setTextSize(size);
        v.setTextColor(getColor(R.color.ui_text_primary)); v.setPadding(0,dp(8),0,dp(8));
        if(bold) v.setTypeface(null,android.graphics.Typeface.BOLD);
        return v;
    }
    private int dp(int value){return (int)(value*getResources().getDisplayMetrics().density);}
    private static String safeMessage(Exception e){return e.getMessage()==null?"خطأ غير محدد":e.getMessage();}
    @Override protected void onDestroy(){
        destroyed=true; executor.execute(()->{if(database!=null){database.close();database=null;}});
        executor.shutdown(); super.onDestroy();
    }
}
