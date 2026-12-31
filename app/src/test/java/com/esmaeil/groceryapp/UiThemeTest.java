package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.view.View;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class UiThemeTest {
    @Test
    public void coreScreensDeclareRightToLeftLayouts() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        assertRootLayoutDirection(context, R.layout.activity_login);
        assertRootLayoutDirection(context, R.layout.activity_main);
        assertRootLayoutDirection(context, R.layout.activity_accounting_operations);
    }

    @Test
    public void semanticPaletteProvidesReadableSurfaceAndTextColors() {
        Context context = ApplicationProvider.getApplicationContext();
        int surface = context.getColor(R.color.ui_surface);
        int background = context.getColor(R.color.ui_background);
        int primaryText = context.getColor(R.color.ui_text_primary);
        int secondaryText = context.getColor(R.color.ui_text_secondary);
        assertNotEquals(surface, background);
        assertNotEquals(primaryText, surface);
        assertNotEquals(secondaryText, surface);
        assertNotNull(context.getDrawable(R.drawable.bg_ui_card));
    }

    private static void assertRootLayoutDirection(Context context, int layoutId)
            throws Exception {
        XmlResourceParser parser = context.getResources().getLayout(layoutId);
        try {
            int event;
            do {
                event = parser.next();
            } while (event != XmlResourceParser.START_TAG
                    && event != XmlResourceParser.END_DOCUMENT);
            assertEquals(View.LAYOUT_DIRECTION_RTL, parser.getAttributeIntValue(
                    "http://schemas.android.com/apk/res/android", "layoutDirection", -1));
        } finally {
            parser.close();
        }
    }
}
