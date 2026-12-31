package com.esmaeil.groceryapp;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.LayoutInflater;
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
    public void coreScreensDeclareRightToLeftLayouts() {
        android.content.Context context = ApplicationProvider.getApplicationContext();
        View login = LayoutInflater.from(context).inflate(R.layout.activity_login, null, false);
        View main = LayoutInflater.from(context).inflate(R.layout.activity_main, null, false);
        View operations = LayoutInflater.from(context)
                .inflate(R.layout.activity_accounting_operations, null, false);
        assertRtl(login);
        assertRtl(main);
        assertRtl(operations);
    }

    @Test
    public void semanticPaletteProvidesReadableSurfaceAndTextColors() {
        android.content.Context context = ApplicationProvider.getApplicationContext();
        int surface = context.getColor(R.color.ui_surface);
        int background = context.getColor(R.color.ui_background);
        int primaryText = context.getColor(R.color.ui_text_primary);
        int secondaryText = context.getColor(R.color.ui_text_secondary);
        assertNotEquals(surface, background);
        assertNotEquals(primaryText, surface);
        assertNotEquals(secondaryText, surface);
        assertNotNull(context.getDrawable(R.drawable.bg_ui_card));
    }

    private static void assertRtl(View view) {
        assertTrue("Expected RTL layout direction",
                view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
    }
}
