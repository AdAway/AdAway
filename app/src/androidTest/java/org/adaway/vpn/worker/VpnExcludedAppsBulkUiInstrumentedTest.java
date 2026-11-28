package org.adaway.vpn.worker;

import static android.content.pm.ApplicationInfo.FLAG_SYSTEM;
import static org.adaway.model.adblocking.AdBlockMethod.VPN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MenuItem;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.appcompat.widget.Toolbar;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.adaway.R;
import org.adaway.helper.PreferenceHelper;
import org.adaway.testing.VisibleTextAction;
import org.adaway.ui.prefs.exclusion.PrefsVpnExcludedAppsActivity;
import org.adaway.util.Constants;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Requires a second installed user fixture named by adawaySecondExclusionFixture. No tunnel. */
@RunWith(AndroidJUnit4.class)
public class VpnExcludedAppsBulkUiInstrumentedTest {
    private static final String ABSENT = "org.adaway.fixture.not_visible";
    private static final long TIMEOUT_MS = 10_000;

    @Test
    public void selectAllExcludesVisibleAppsAndPreservesHiddenEntriesOnReopen() {
        exerciseBulkAction(true);
    }

    @Test
    public void deselectAllIncludesVisibleAppsAndPreservesHiddenEntriesOnReopen() {
        exerciseBulkAction(false);
    }

    @SuppressLint("QueryPermissionsNeeded")
    private void exerciseBulkAction(boolean select) {
        String second = InstrumentationRegistry.getArguments().getString("adawaySecondExclusionFixture");
        assumeTrue("Install a second visible user fixture and pass -e adawaySecondExclusionFixture PACKAGE",
                second != null && !second.isEmpty());
        Context context = ApplicationProvider.getApplicationContext();
        String first = InstrumentationRegistry.getInstrumentation().getContext().getPackageName();
        Set<String> visible = new HashSet<>();
        boolean foundSystemPackage = false;
        for (ApplicationInfo app : context.getPackageManager().getInstalledApplications(0)) {
            assertFalse("The unavailable fixture name must not be visible to AdAway",
                    ABSENT.equals(app.packageName));
            if ((app.flags & FLAG_SYSTEM) != 0) {
                foundSystemPackage |= "android".equals(app.packageName);
            } else if (!context.getPackageName().equals(app.packageName)) {
                visible.add(app.packageName);
            }
        }
        assertTrue("Missing system package for hidden-entry check", foundSystemPackage);
        assertFalse("Need two distinct fixture packages", first.equals(second));
        assertTrue("Expected selectable fixture: " + first, visible.contains(first));
        assertTrue("Expected selectable fixture: " + second, visible.contains(second));

        Set<String> hidden = new HashSet<>(Arrays.asList(context.getPackageName(), "android", ABSENT));
        Set<String> initiallyChecked = new HashSet<>(visible);
        if (select) {
            initiallyChecked.remove(first);
            initiallyChecked.remove(second);
        }
        Set<String> finallyChecked = select ? visible : Collections.emptySet();
        Set<String> seed = new HashSet<>(hidden);
        seed.addAll(initiallyChecked);
        Set<String> expectedSaved = new HashSet<>(hidden);
        expectedSaved.addAll(finallyChecked);

        SharedPreferences prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE);
        String method = context.getString(R.string.pref_ad_block_method_key);
        String system = context.getString(R.string.pref_vpn_excluded_system_apps_key);
        String user = context.getString(R.string.pref_vpn_excluded_user_apps_key);
        SharedPreferences.Editor restore = prefs.edit().remove(method).remove(system).remove(user);
        if (prefs.contains(method)) restore.putInt(method, prefs.getInt(method, 0));
        if (prefs.contains(system)) restore.putString(system, prefs.getString(system, null));
        if (prefs.contains(user)) restore.putStringSet(user,
                new HashSet<>(PreferenceHelper.getVpnExcludedApps(context)));
        try {
            assertTrue(prefs.edit().putInt(method, VPN.toCode()).putString(system, "none")
                    .putStringSet(user, seed).commit());
            PrefsVpnExcludedAppsActivity[] previous = new PrefsVpnExcludedAppsActivity[1];
            try (ActivityScenario<PrefsVpnExcludedAppsActivity> picker =
                         ActivityScenario.launchActivityForResult(
                                 new Intent(context, PrefsVpnExcludedAppsActivity.class))) {
                assertSwitches(picker, visible, initiallyChecked);
                clickBulkAction(picker, select);
                assertEquals("Saved exclusions immediately after the menu action", expectedSaved,
                        prefs.getStringSet(user, null));
                assertSwitches(picker, visible, finallyChecked);
                awaitFocusedPicker(picker);
                picker.onActivity(activity -> previous[0] = activity);
                assertTrue("System Back was not dispatched", InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
                long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
                while (picker.getState() == Lifecycle.State.RESUMED
                        && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50);
                assertFalse("System Back left the focused child picker RESUMED",
                        picker.getState() == Lifecycle.State.RESUMED);
            }
            try (ActivityScenario<PrefsVpnExcludedAppsActivity> reopened =
                         ActivityScenario.launchActivityForResult(
                                 new Intent(context, PrefsVpnExcludedAppsActivity.class))) {
                reopened.onActivity(activity -> assertNotSame("Must reopen a fresh picker", previous[0], activity));
                assertSwitches(reopened, visible, finallyChecked);
                assertEquals("Saved exclusions after reopen", expectedSaved, prefs.getStringSet(user, null));
                Set<String> disallowed = new HashSet<>();
                VpnBuilder.excludeApplicationsFromVpn(context, disallowed::add);
                assertEquals("Builder disallow calls (not UID traffic)", finallyChecked, disallowed);
            }
        } finally {
            assertTrue("Could not restore picker preferences", restore.commit());
        }
    }

    static void awaitFocusedPicker(ActivityScenario<PrefsVpnExcludedAppsActivity> picker) {
        boolean[] state = new boolean[4];
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        do {
            if (picker.getState() == Lifecycle.State.RESUMED) {
                picker.onActivity(activity -> {
                    Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
                    WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(bar);
                    state[0] = activity.hasWindowFocus();
                    state[1] = bar.isOverflowMenuShowing();
                    state[2] = bar.isOverflowMenuShowPending();
                    state[3] = insets == null || insets.isVisible(WindowInsetsCompat.Type.ime());
                });
                if (state[0] && !state[1] && !state[2] && !state[3]) return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Picker not ready: lifecycle=" + picker.getState() + " focus=" + state[0]
                + " overflow=" + state[1] + " pending=" + state[2] + " IME visible/unknown=" + state[3]);
    }

    static void clickBulkAction(ActivityScenario<PrefsVpnExcludedAppsActivity> picker, boolean select) {
        String[] menuLabel = new String[1];
        picker.onActivity(activity -> {
            Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
            assertNotNull("Missing picker toolbar", bar);
            MenuItem item = bar.getMenu().findItem(select ? R.id.select_all : R.id.deselect_all);
            assertNotNull("Bulk action missing from menu", item);
            assertTrue("Bulk action unavailable", item.isVisible() && item.isEnabled());
            menuLabel[0] = activity.getString(select
                    ? R.string.pref_vpn_exclude_user_apps_select_all
                    : R.string.pref_vpn_exclude_user_apps_deselect_all);
            assertEquals(menuLabel[0], item.getTitle().toString());
            assertTrue("Could not open the displayed overflow menu", bar.showOverflowMenu());
        });
        VisibleTextAction.click(menuLabel[0]);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    static void assertSwitches(ActivityScenario<PrefsVpnExcludedAppsActivity> picker,
                                       Set<String> visible, Set<String> checked) {
        int[] start = new int[1];
        picker.onActivity(activity -> {
            RecyclerView rows = activity.findViewById(R.id.vpn_excluded_app_list);
            assertEquals("Selectable row count", visible.size(), rows.getAdapter().getItemCount());
            // Inspect currently displayed switches before scrolling can recycle any stale ones.
            LinearLayoutManager layout = (LinearLayoutManager) rows.getLayoutManager();
            start[0] = Math.max(0, layout.findFirstCompletelyVisibleItemPosition());
        });
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < visible.size(); i++) {
            int position = (start[0] + i) % visible.size();
            String[] observed = new String[1];
            long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
            do {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                picker.onActivity(activity -> {
                    RecyclerView rows = activity.findViewById(R.id.vpn_excluded_app_list);
                    if (rows.hasPendingAdapterUpdates() || rows.isAnimating()) return;
                    RecyclerView.ViewHolder holder = rows.findViewHolderForAdapterPosition(position);
                    SwitchCompat toggle = holder == null ? null : holder.itemView.findViewById(R.id.excludedSwitch);
                    if (toggle == null || !toggle.isShown() || !toggle.getGlobalVisibleRect(new Rect())) {
                        rows.scrollToPosition(position);
                        return;
                    }
                    TextView label = holder.itemView.findViewById(R.id.packageTextView);
                    String pkg = label.getText().toString();
                    assertEquals("Rendered switch for " + pkg, checked.contains(pkg), toggle.isChecked());
                    observed[0] = pkg;
                });
                if (observed[0] == null) SystemClock.sleep(50);
            } while (observed[0] == null && SystemClock.uptimeMillis() < deadline);
            assertNotNull("No visible switch at position " + position, observed[0]);
            assertTrue("Duplicate package row: " + observed[0], seen.add(observed[0]));
        }
        assertEquals("Only visible non-system packages other than AdAway have switches", visible, seen);
    }
}
