package com.esmaeil.groceryapp;
import static org.junit.Assert.*;
import android.content.Context; import android.content.res.XmlResourceParser; import android.view.View;
import androidx.test.core.app.ApplicationProvider; import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner; import org.robolectric.annotation.Config;
@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class UiDesignContractTest {
 @Test public void identityAndPrimaryScreensAreRtl() throws Exception { Context c=ApplicationProvider.getApplicationContext(); assertEquals("محاسبة بقالتي",AppIdentity.APP_NAME); assertNotNull(c.getDrawable(R.drawable.ic_launcher)); assertRtl(c,R.layout.activity_login); assertRtl(c,R.layout.activity_main); }
 @Test public void semanticThemeResourcesAreDistinctAndComplete() { Context c=ApplicationProvider.getApplicationContext(); assertNotEquals(c.getColor(R.color.ui_background),c.getColor(R.color.ui_surface)); assertNotEquals(c.getColor(R.color.ui_text_primary),c.getColor(R.color.ui_surface)); assertNotNull(c.getDrawable(R.drawable.bg_ui_card)); assertNotNull(c.getDrawable(R.drawable.bg_ui_hero)); assertNotNull(c.getDrawable(R.drawable.bg_ui_input)); }
 @Test public void cashierDashboardDoesNotExposeAdministrativeSections() {
  assertTrue(SessionManager.isAllowed(AppUser.ROLE_CASHIER,SessionManager.Permission.POST_SALE));
  assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,SessionManager.Permission.MANAGE_INVENTORY));
  assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
  assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,SessionManager.Permission.MANAGE_ACCOUNTING));
  assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,SessionManager.Permission.MANAGE_USERS));
 }
 @Test public void roomSchemaVersionIsFifteenWithV14Migration() { assertEquals(15,AppDatabase.SCHEMA_VERSION); assertNotNull(AppDatabase.MIGRATION_14_15); }
 @Test public void cashierDirectSaleHasBarcodeScanAndEditableCartEntry() {
  Context c=ApplicationProvider.getApplicationContext();
  android.view.LayoutInflater inflater=android.view.LayoutInflater.from(c);
  View screen=inflater.inflate(R.layout.activity_main,null,false);
  assertNotNull(screen.findViewById(R.id.btnScanSaleBarcode));
  assertNotNull(screen.findViewById(R.id.tvSaleCart));
 }
 private static void assertRtl(Context c,int id)throws Exception { XmlResourceParser p=c.getResources().getLayout(id); try { int e; do { e=p.next(); } while(e!=XmlResourceParser.START_TAG&&e!=XmlResourceParser.END_DOCUMENT); assertEquals(View.LAYOUT_DIRECTION_RTL,p.getAttributeIntValue("http://schemas.android.com/apk/res/android","layoutDirection",-1)); } finally { p.close(); } }
}