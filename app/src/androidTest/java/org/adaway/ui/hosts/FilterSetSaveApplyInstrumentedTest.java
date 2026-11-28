package org.adaway.ui.hosts;

import static org.adaway.db.entity.ListType.BLOCKED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.CompoundButton;
import android.widget.TextView;

import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.WorkQuery;

import com.google.android.material.appbar.MaterialToolbar;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.RuleKind;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.home.HomeActivity;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

@RunWith(AndroidJUnit4.class)
public class FilterSetSaveApplyInstrumentedTest {
    private static final int TIMEOUT_MS = 10_000;
    private static final int SOURCE_A_ID = 2011;
    private static final int SOURCE_B_ID = 2012;
    private static final int SOURCE_C_ID = 2013;
    private static final int SOURCE_D_ID = 2014;
    private static final String SOURCE_A_URL = "https://filter-set.test/a.txt";
    private static final String SOURCE_B_URL = "https://filter-set.test/b.txt";
    private static final String SOURCE_C_URL = "https://filter-set.test/c.txt";
    private static final String SOURCE_D_URL = "https://filter-set.test/d.txt";
    private static final String SAVED_SET_NAME = "Travel Pack";
    private static final String RENAMED_SET_NAME = "Weekend Pack";
    private static final String FILTER_SETS_PREFS = "filter_sets";
    private static final String MISSING_URL = "https://filter-set.test/not-on-device.txt";

    private Context context;
    private final AtomicBoolean manualUpdateRequested = new AtomicBoolean();

    @Before
    public void setUp() {
        this.context = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(this.context, "set up filter sets");
        clearFilterSets(this.context);
        resetWorkManager(this.context);
        AppDatabase.getInstance(this.context).getOpenHelper().getWritableDatabase();
        waitForDiskIoIdle();
        resetSources(this.context);
        seedSources(this.context);
    }

    @After
    public void tearDown() {
        finishResumedActivities();
        if (this.context != null) {
            resetSources(this.context);
            clearFilterSets(this.context);
            resetWorkManager(this.context);
            InstrumentedTestState.resetForPassiveRootUi(this.context, "tear down filter sets");
        }
    }

    @Test(timeout = 120_000)
    public void saveFilterSetValidationThenApplyRestoresSavedSelection() throws Exception {
        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        navigateToSources(scenario);
        HomeActivity homeActivity = waitForHomeActivity();
        waitForSourceRowsLoaded();

        clickToolbarAction(homeActivity, R.id.action_hosts_save_filter_set);
        clickAccessibilityText(this.context.getString(R.string.button_save));
        assertAccessibilityText(this.context.getString(R.string.filter_set_name_empty));
        assertFalse(FilterSetStore.hasSet(this.context, SAVED_SET_NAME));

        setEditableAccessibilityText(SAVED_SET_NAME);
        clickAccessibilityText(this.context.getString(R.string.button_save));
        waitForSavedSet(SAVED_SET_NAME, setOf(SOURCE_A_URL, SOURCE_B_URL));
        assertEquals(SAVED_SET_NAME, FilterSetStore.getActiveProfile(this.context));

        applySelectionDirectly(setOf(SOURCE_C_URL));
        waitForSourceEnabled(SOURCE_A_ID, false);
        waitForSourceEnabled(SOURCE_B_ID, false);
        waitForSourceEnabled(SOURCE_C_ID, true);

        clickToolbarAction(homeActivity, R.id.action_hosts_apply_filter_set);
        clickAccessibilityText(SAVED_SET_NAME);
        assertAccessibilityText(
                this.context.getString(R.string.filter_set_apply_preview_title, SAVED_SET_NAME));
        assertAccessibilityText(this.context.getString(
                R.string.filter_set_apply_preview_message, 2, 1, 0));
        assertAccessibilityText(
                this.context.getString(R.string.filter_set_apply_preview_disable_warning));

        clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_apply));
        waitForSourceEnabled(SOURCE_A_ID, true);
        waitForSourceEnabled(SOURCE_B_ID, true);
        waitForSourceEnabled(SOURCE_C_ID, false);
        waitForListRowsEnabled(SOURCE_A_ID, true);
        waitForListRowsEnabled(SOURCE_B_ID, true);
        waitForListRowsEnabled(SOURCE_C_ID, false);
        assertEquals(SAVED_SET_NAME, FilterSetStore.getActiveProfile(this.context));
    }

    @Test(timeout = 120_000)
    public void emptyPreviewCancelThenApplyDisablesOnlyNonUserSources() throws Exception {
        exerciseDisableWarning(setOf(), setOf(SOURCE_A_URL, SOURCE_B_URL));
    }

    @Test(timeout = 120_000)
    public void emptyPreviewWithNoEnabledSourcesDisclosesZeroBeforeApply() throws Exception {
        exerciseDisableWarning(setOf(), setOf());
    }

    @Test(timeout = 120_000)
    public void missingOnlyPreviewCancelThenApplyDoesNotCreateOrFetchTargets() throws Exception {
        exerciseDisableWarning(setOf(MISSING_URL), setOf(SOURCE_A_URL, SOURCE_B_URL));
    }

    @Test(timeout = 120_000)
    public void missingOnlyPreviewWithNoEnabledSourcesDisclosesZeroBeforeApply() throws Exception {
        exerciseDisableWarning(setOf(MISSING_URL), setOf());
    }

    private void exerciseDisableWarning(Set<String> target, Set<String> initial) throws Exception {
        seedPreview(initial, target);
        int title = target.isEmpty() ? R.string.filter_set_apply_empty_title
                : R.string.filter_set_apply_missing_only_title;
        int message = target.isEmpty() ? R.string.filter_set_apply_empty_message
                : R.string.filter_set_apply_missing_only_message;
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            for (int button : new int[]{R.string.button_cancel, R.string.checkbox_list_context_apply}) {
                openPreview(scenario, SAVED_SET_NAME);
                assertAccessibilityText(context.getString(title));
                assertAccessibilityText(context.getString(message, initial.size()));
                assertPreviewState(FilterSetStore.PROFILE_SAFE, initial);
                assertNoUnexpectedWork();

                if (button == R.string.button_cancel && target.isEmpty() && !initial.isEmpty()) {
                    // Cancel must not replay the selection from when the warning was opened.
                    initial = setOf(SOURCE_B_URL, SOURCE_C_URL);
                    applySelectionDirectly(initial);
                }
                finishPreview(button);
                boolean applied = button == R.string.checkbox_list_context_apply;
                assertPreviewState(applied ? SAVED_SET_NAME : FilterSetStore.PROFILE_SAFE,
                        applied ? setOf() : initial);
                assertEquals(target, FilterSetStore.getSetUrls(context, SAVED_SET_NAME));
                assertNoUnexpectedWork();
            }
        }
    }

    @Test(timeout = 120_000)
    public void exactActivePreviewCloseAndBackPreservePendingDownload() throws Exception {
        exerciseExactPreview(setOf(SOURCE_A_URL, SOURCE_B_URL));
    }

    @Test(timeout = 120_000)
    public void exactEmptyActivePreviewCloseAndBackPreservePendingDownload() throws Exception {
        exerciseExactPreview(setOf());
    }

    private void exerciseExactPreview(Set<String> initial) throws Exception {
        seedPreview(initial, initial);
        // The stored active spelling differs; both names identify the same opaque profile ID.
        FilterSetStore.setActiveProfile(context, "travel PACK");
        OneTimeWorkRequest pending = new OneTimeWorkRequest.Builder(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class)
                .setInitialDelay(1, TimeUnit.DAYS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(SourceUpdateService.WORK_NAME_NOW,
                ExistingWorkPolicy.KEEP, pending).getResult().get(5, TimeUnit.SECONDS);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            long revision = selectionRevision();
            for (boolean back : new boolean[]{false, true}) {
                openPreview(scenario, SAVED_SET_NAME);
                String title = context.getString(R.string.filter_set_apply_no_change_title);
                assertAccessibilityText(title);
                assertAccessibilityText(context.getString(R.string.filter_set_apply_no_change_active_message));
                assertAccessibilityText(context.getString(R.string.button_close));
                assertAccessibilityTextNotVisible(title, context.getString(R.string.checkbox_list_context_apply));
                assertAccessibilityTextNotVisible(title, context.getString(R.string.filter_set_apply_set_active_button));
                if (back) {
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    awaitPreviewDismissed();
                } else {
                    finishPreview(R.string.button_close);
                }
                assertPreviewState(SAVED_SET_NAME, initial);
                assertEquals(revision, selectionRevision());
                assertNoUnexpectedWork(pending.getId());
            }
        }
    }

    @Test(timeout = 120_000)
    public void equalMembershipCancelThenSetActiveChangesOnlyProfileIdentity() throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        seedPreview(initial, initial);
        UUID scheduled = registerDelayedWeeklySchedule();
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            long revision = selectionRevision();
            Map<String, ?> before = context.getSharedPreferences(FILTER_SETS_PREFS,
                    Context.MODE_PRIVATE).getAll();
            for (int button : new int[]{R.string.button_cancel, R.string.filter_set_apply_set_active_button}) {
                openIdentityPreview(scenario);
                assertPreviewState(FilterSetStore.PROFILE_SAFE, initial);
                finishPreview(button);
                String active = button == R.string.button_cancel ? FilterSetStore.PROFILE_SAFE : SAVED_SET_NAME;
                assertPreviewState(active, initial);
                Map<String, ?> after = context.getSharedPreferences(FILTER_SETS_PREFS,
                        Context.MODE_PRIVATE).getAll();
                for (String key : before.keySet()) {
                    if (!key.equals("active_profile") && !key.equals("active_profile_id")) {
                        assertEquals(key, before.get(key), after.get(key));
                    }
                }
                assertEquals(before.keySet(), after.keySet());
                assertEquals(revision, selectionRevision());
                assertNoUnexpectedWork(scheduled);
            }
        }
    }

    @Test(timeout = 120_000)
    public void setActiveRefusesSelectionChangedWhilePreviewOpen() throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        seedPreview(initial, initial);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openIdentityPreview(scenario);
            applySelectionDirectly(setOf(SOURCE_C_URL));
            finishPreview(R.string.filter_set_apply_set_active_button);
            assertAccessibilityText(context.getString(R.string.filter_set_changed_since_preview));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, setOf(SOURCE_C_URL));
            assertNoUnexpectedWork();
        }
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesSavedUrlsChangedWhilePreviewOpen() throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        seedPreview(initial, setOf(SOURCE_C_URL));
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 2, 0));
            FilterSetStore.saveSet(context, SAVED_SET_NAME, setOf(SOURCE_B_URL));
            finishPreview(R.string.checkbox_list_context_apply);
            assertAccessibilityText(context.getString(R.string.filter_set_changed_since_preview));
            assertEquals(setOf(SOURCE_B_URL), FilterSetStore.getSetUrls(context, SAVED_SET_NAME));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, initial);
            assertNoUnexpectedWork();
        }
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesRenamedProfileWhilePreviewOpen() throws Exception {
        assertOriginalProfileRequired(() -> {
            assertTrue(FilterSetStore.renameSet(context, SAVED_SET_NAME, RENAMED_SET_NAME));
            assertEquals(setOf(SOURCE_C_URL), FilterSetStore.getSetUrls(context, RENAMED_SET_NAME));
        });
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesDeletedProfileWhilePreviewOpen() throws Exception {
        assertOriginalProfileRequired(() -> {
            assertTrue(FilterSetStore.deleteSet(context, SAVED_SET_NAME));
            assertFalse(FilterSetStore.hasSet(context, SAVED_SET_NAME));
        });
    }

    @Test(timeout = 120_000)
    public void applyRefusesRenameWhileWaitingForRoomWriter() throws Exception {
        assertProfileEditWinsWhileWaiting(false);
    }

    @Test(timeout = 120_000)
    public void setActiveRefusesDeletionWhileWaitingForRoomWriter() throws Exception {
        assertProfileEditWinsWhileWaiting(true);
    }

    @Test
    public void committedIdentityFollowsRenameButNeverItsSameNameReplacement() {
        Set<String> urls = setOf(SOURCE_C_URL);
        FilterSetStore.saveSet(context, SAVED_SET_NAME, urls);
        String id = FilterSetStore.getSetIdForDisplayName(context, SAVED_SET_NAME);
        assertNotNull(id);
        assertTrue(FilterSetStore.renameSet(context, SAVED_SET_NAME, RENAMED_SET_NAME));
        FilterSetStore.saveSet(context, SAVED_SET_NAME, urls);

        FilterSetStore.activateCommittedProfile(context, id, urls);
        assertEquals(RENAMED_SET_NAME, FilterSetStore.getActiveProfile(context));
        assertEquals(id, context.getSharedPreferences(FILTER_SETS_PREFS, Context.MODE_PRIVATE)
                .getString("active_profile_id", null));

        FilterSetStore.setActiveProfile(context, FilterSetStore.PROFILE_SAFE);
        assertTrue(FilterSetStore.deleteSet(context, RENAMED_SET_NAME));
        FilterSetStore.activateCommittedProfile(context, id, urls);
        assertEquals(FilterSetStore.PROFILE_CUSTOM, FilterSetStore.getActiveProfile(context));
        assertEquals(urls, FilterSetStore.getSetUrls(context, SAVED_SET_NAME));
    }

    private void assertProfileEditWinsWhileWaiting(boolean identityOnly) throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        Set<String> target = identityOnly ? initial : setOf(SOURCE_C_URL);
        seedPreview(initial, target);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            if (identityOnly) {
                openIdentityPreview(scenario);
            } else {
                openPreview(scenario, SAVED_SET_NAME);
                assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 2, 0));
            }
            FutureTask<Thread> worker = new FutureTask<>(Thread::currentThread);
            AppExecutors.getInstance().diskIO().execute(worker);
            Thread disk = worker.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            AppDatabase.getInstance(context).runInTransaction(() -> {
                clickAccessibilityText(context.getString(identityOnly
                        ? R.string.filter_set_apply_set_active_button : R.string.checkbox_list_context_apply));
                awaitConfirmationTransactionEntry(disk);
                FutureTask<Boolean> edit = new FutureTask<>(() -> identityOnly
                        ? FilterSetStore.deleteSet(context, SAVED_SET_NAME)
                        : FilterSetStore.renameSet(context, SAVED_SET_NAME, RENAMED_SET_NAME));
                AppExecutors.getInstance().mainThread().execute(edit);
                // A lock taken before Room entry would strand main until this transaction ends.
                assertTrue(edit.get(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                return null;
            });
            awaitPreviewDismissed();
            assertAccessibilityText(context.getString(R.string.filter_set_missing));
            assertFalse(FilterSetStore.hasSet(context, SAVED_SET_NAME));
            if (!identityOnly) assertEquals(target, FilterSetStore.getSetUrls(context, RENAMED_SET_NAME));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, initial);
            assertNoUnexpectedWork();
        }
    }

    private static void awaitConfirmationTransactionEntry(Thread disk) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            boolean confirmation = false;
            boolean room = false;
            for (StackTraceElement frame : disk.getStackTrace()) {
                confirmation |= frame.getClassName().equals(HostsSourcesFragment.class.getName());
                room |= frame.getClassName().equals(androidx.room.RoomDatabase.class.getName())
                        && (frame.getMethodName().equals("runInTransaction")
                            || frame.getMethodName().equals("beginTransaction"));
            }
            if (confirmation && room) return;
            SystemClock.sleep(10);
        }
        throw new AssertionError("Confirmation did not reach the held Room transaction");
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesSameNameSameUrlsReplacementWhilePreviewOpen() throws Exception {
        assertOriginalProfileRequired(() -> {
            String original = FilterSetStore.getSetIdForDisplayName(context, SAVED_SET_NAME);
            assertNotNull(original);
            assertTrue(FilterSetStore.deleteSet(context, SAVED_SET_NAME));
            FilterSetStore.saveSet(context, SAVED_SET_NAME, setOf(SOURCE_C_URL));
            assertFalse(original.equals(FilterSetStore.getSetIdForDisplayName(context, SAVED_SET_NAME)));
        });
    }

    private void assertOriginalProfileRequired(Runnable mutateProfile) throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        seedPreview(initial, setOf(SOURCE_C_URL));
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 2, 0));
            mutateProfile.run();
            finishPreview(R.string.checkbox_list_context_apply);
            assertAccessibilityText(context.getString(R.string.filter_set_missing));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, initial);
            assertNoUnexpectedWork();
        }
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesNewEnabledRowUntilLargerDisableIsReviewed() throws Exception {
        seedPreview(setOf(SOURCE_A_URL, SOURCE_B_URL), setOf(SOURCE_C_URL));
        UUID scheduled = registerDelayedWeeklySchedule();
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 2, 0));
            runDatabaseWork(context, db -> db.runInTransaction(() -> {
                db.hostsSourceDao().insert(seedSource(SOURCE_D_ID, "Additional enabled source",
                        SOURCE_D_URL, true));
                db.hostsListItemDao().insert(seedItem(SOURCE_D_ID, "filter-set-delta.example", true));
            }));
            finishPreview(R.string.checkbox_list_context_apply);
            assertAccessibilityText(context.getString(R.string.filter_set_changed_since_preview));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, setOf(SOURCE_A_URL, SOURCE_B_URL, SOURCE_D_URL),
                    SOURCE_A_URL, SOURCE_B_URL, SOURCE_C_URL, SOURCE_D_URL);
            assertNoUnexpectedWork(scheduled);

            assertAccessibilityText("Additional enabled source");
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 3, 0));
            finishPreview(R.string.checkbox_list_context_apply);
            assertPreviewState(SAVED_SET_NAME, setOf(SOURCE_C_URL),
                    SOURCE_A_URL, SOURCE_B_URL, SOURCE_C_URL, SOURCE_D_URL);
            assertEquals(FilterSetStore.SCHEDULE_WEEKLY, FilterSetStore.getSchedule(context, SAVED_SET_NAME));
            assertEquals(4, FilterSetStore.getScheduleWeekdayIso(context, SAVED_SET_NAME));
            assertEquals(7, FilterSetStore.getScheduleHour(context, SAVED_SET_NAME));
            assertEquals(25, FilterSetStore.getScheduleMinute(context, SAVED_SET_NAME));
            assertEquals(12345L, FilterSetStore.getLastRun(context, SAVED_SET_NAME));
            assertNoUnexpectedWork(scheduled);
        }
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesDifferentDisableUrlWithSameCounts() throws Exception {
        seedPreview(setOf(SOURCE_A_URL), setOf(SOURCE_C_URL));
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 1, 0));
            applySelectionDirectly(setOf(SOURCE_B_URL));
            finishPreview(R.string.checkbox_list_context_apply);
            assertAccessibilityText(context.getString(R.string.filter_set_changed_since_preview));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, setOf(SOURCE_B_URL));
            assertNoUnexpectedWork();
        }
    }

    @Test(timeout = 120_000)
    public void firstApplyRefusesDifferentAvailableTargetWithSameCounts() throws Exception {
        Set<String> initial = setOf(SOURCE_A_URL, SOURCE_B_URL);
        seedPreview(initial, setOf(SOURCE_C_URL, MISSING_URL));
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToPreviewSources(scenario);
            openPreview(scenario, SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_message, 1, 2, 0));
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_missing, 1));
            // The same physical row now represents the other saved URL; the counts still match.
            runDatabaseWork(context, db -> {
                HostsSource row = db.hostsSourceDao().getById(SOURCE_C_ID).orElseThrow();
                row.setUrl(MISSING_URL);
                db.hostsSourceDao().update(row);
            });
            finishPreview(R.string.checkbox_list_context_apply);
            assertAccessibilityText(context.getString(R.string.filter_set_changed_since_preview));
            assertPreviewState(FilterSetStore.PROFILE_SAFE, initial, SOURCE_A_URL, SOURCE_B_URL, MISSING_URL);
            assertNoUnexpectedWork();
        }
    }

    private UUID registerDelayedWeeklySchedule() throws Exception {
        FilterSetStore.setSchedule(context, SAVED_SET_NAME, FilterSetStore.SCHEDULE_WEEKLY, 4, 7, 25);
        FilterSetStore.setLastRun(context, SAVED_SET_NAME, 12345L);
        PeriodicWorkRequest scheduled = new PeriodicWorkRequest.Builder(FilterSetUpdateWorker.class,
                1, TimeUnit.HOURS).setInitialDelay(1, TimeUnit.DAYS).build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(FilterSetUpdateService.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP, scheduled).getResult().get(5, TimeUnit.SECONDS);
        return scheduled.getId();
    }

    private void seedPreview(Set<String> initial, Set<String> target) {
        org.adaway.helper.PreferenceHelper.setAbBlockMethod(context,
                org.adaway.model.adblocking.AdBlockMethod.VPN);
        FilterSetStore.setGlobalSchedule(context, FilterSetStore.SCHEDULE_OFF, 1, 3, 0);
        applySelectionDirectly(initial);
        runDatabaseWork(context, db -> {
            db.hostsListItemDao().insert(seedItem(HostsSource.USER_SOURCE_ID, "user-on.example", true));
            db.hostsListItemDao().insert(seedItem(HostsSource.USER_SOURCE_ID, "user-off.example", false));
        });
        FilterSetStore.savePresetProfile(context, FilterSetStore.PROFILE_SAFE, initial);
        FilterSetStore.saveSet(context, SAVED_SET_NAME, target);
    }

    private void navigateToPreviewSources(ActivityScenario<HomeActivity> scenario) {
        navigateToSources(scenario);
        scenario.onActivity(home -> new ViewModelProvider(home).get(HostsSourcesViewModel.class)
                .getApplyStatus().observe(home, status -> {
                    if (status == HostsSourcesViewModel.ApplyStatus.RUNNING
                            || status == HostsSourcesViewModel.ApplyStatus.BUSY) {
                        manualUpdateRequested.set(true);
                    }
                }));
    }

    private void openPreview(ActivityScenario<HomeActivity> scenario, String name) throws Exception {
        assertAccessibilityText("Filter set proof Alpha");
        scenario.onActivity(home -> {
            MaterialToolbar toolbar = home.findViewById(R.id.hosts_sources_toolbar);
            assertTrue(toolbar.isShown() && toolbar.showOverflowMenu());
        });
        clickAccessibilityText(context.getString(R.string.menu_apply_filter_set));
        clickAccessibilityText(name);
    }

    private void openIdentityPreview(ActivityScenario<HomeActivity> scenario) throws Exception {
        openPreview(scenario, SAVED_SET_NAME);
        assertAccessibilityText(context.getString(R.string.filter_set_apply_no_change_title));
        assertAccessibilityText(context.getString(R.string.filter_set_apply_set_active_message, SAVED_SET_NAME));
    }

    private void finishPreview(int button) throws Exception {
        clickAccessibilityText(context.getString(button));
        awaitPreviewDismissed();
    }

    private static void awaitPreviewDismissed() throws Exception {
        assertAccessibilityText("Filter set proof Alpha");
        waitForDiskIoIdle();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private long selectionRevision() {
        return ((AdAwayApplication) context.getApplicationContext()).getPendingSourceApply()
                .settledSelectionRevision();
    }

    private void assertPreviewState(String active, Set<String> enabled) {
        assertPreviewState(active, enabled, SOURCE_A_URL, SOURCE_B_URL, SOURCE_C_URL);
    }

    private void assertPreviewState(String active, Set<String> enabled, String... available) {
        AppDatabase db = AppDatabase.getInstance(context);
        assertEquals(setOf(available), db.hostsSourceDao().getAll()
                .stream().map(HostsSource::getUrl).collect(Collectors.toSet()));
        assertEquals(enabled, db.hostsSourceDao().getEnabled().stream()
                .map(HostsSource::getUrl).collect(Collectors.toSet()));
        Map<String, HostListItem> rules = db.hostsListItemDao().getAll().stream()
                .collect(Collectors.toMap(HostListItem::getHost, item -> item));
        assertEquals(available.length + 2, rules.size());
        int[] ids = {SOURCE_A_ID, SOURCE_B_ID, SOURCE_C_ID, SOURCE_D_ID};
        String[] hosts = {"filter-set-alpha.example", "filter-set-beta.example",
                "filter-set-gamma.example", "filter-set-delta.example"};
        for (int i = 0; i < available.length; i++) {
            assertEquals(available[i], db.hostsSourceDao().getById(ids[i]).orElseThrow().getUrl());
            assertPreviewRule(rules, hosts[i], ids[i], enabled.contains(available[i]));
        }
        assertTrue(db.hostsSourceDao().getById(HostsSource.USER_SOURCE_ID).orElseThrow().isEnabled());
        assertPreviewRule(rules, "user-on.example", HostsSource.USER_SOURCE_ID, true);
        assertPreviewRule(rules, "user-off.example", HostsSource.USER_SOURCE_ID, false);
        assertEquals(active, FilterSetStore.getActiveProfile(context));
        String id = FilterSetStore.getSetIdForDisplayName(context, active);
        assertNotNull(id);
        assertEquals(id, context.getSharedPreferences(FILTER_SETS_PREFS, Context.MODE_PRIVATE)
                .getString("active_profile_id", null));
    }

    private static void assertPreviewRule(Map<String, HostListItem> rules, String host,
            int sourceId, boolean enabled) {
        HostListItem rule = rules.get(host);
        assertNotNull(host, rule);
        assertEquals(host, sourceId, rule.getSourceId());
        assertEquals(host, BLOCKED, rule.getType());
        assertEquals(host, RuleKind.EXACT, rule.getKind());
        assertEquals(host, enabled, rule.isEnabled());
    }

    private void assertNoUnexpectedWork(UUID... expectedIds) throws Exception {
        assertFalse("Preview requested a manual Sources update/apply", manualUpdateRequested.get());
        // Include finished jobs, so a fast update cannot vanish from an active-only check.
        List<WorkInfo> jobs = WorkManager.getInstance(context).getWorkInfos(
                WorkQuery.Builder.fromStates(Arrays.asList(WorkInfo.State.values())).build())
                .get(5, TimeUnit.SECONDS);
        assertEquals(new HashSet<>(Arrays.asList(expectedIds)),
                jobs.stream().map(WorkInfo::getId).collect(Collectors.toSet()));
        for (WorkInfo job : jobs) {
            assertEquals(WorkInfo.State.ENQUEUED, job.getState());
            assertEquals(0, job.getRunAttemptCount());
            assertEquals(0, job.getGeneration());
        }
    }

    @Test(timeout = 120_000)
    public void savingNamedSetBehindPendingCategoryWriteStoresNewUrlsAndRemainsActive()
            throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToSources(scenario);
            HomeActivity activity = waitForHomeActivity();
            assertAccessibilityText("Filter set proof Alpha");

            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            AppExecutors.getInstance().diskIO().execute(() -> {
                entered.countDown();
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    exited.countDown();
                }
            });
            try {
                assertTrue("Disk gate did not start", entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                scenario.onActivity(home -> {
                    // The three fixture URLs belong to Custom; only Gamma starts disabled.
                    CompoundButton master = home.findViewById(R.id.categorySwitch);
                    assertNotNull(master);
                    assertEquals(context.getString(R.string.filter_category_toggle_description,
                            context.getString(R.string.filter_category_custom)),
                            master.getContentDescription().toString());
                    assertTrue(master.isShown() && master.isEnabled() && !master.isChecked());
                    assertTrue(master.performClick());
                });
                clickToolbarAction(activity, R.id.action_hosts_save_filter_set);
                setEditableAccessibilityText(SAVED_SET_NAME);
                clickAccessibilityText(context.getString(R.string.button_save));
                // Wait for the accepted dialog action, not just the injected click.
                assertAccessibilityText("Filter set proof Alpha");
                assertEquals("Save must be submitted while the category write is pending",
                        1L, exited.getCount());
                assertFalse(AppDatabase.getInstance(context).hostsSourceDao()
                        .getById(SOURCE_C_ID).orElseThrow().isEnabled());
            } finally {
                release.countDown();
                waitForDiskIoIdle();
            }
            assertTrue(AppDatabase.getInstance(context).hostsSourceDao()
                    .getById(SOURCE_C_ID).orElseThrow().isEnabled());
            assertEquals(setOf(SOURCE_A_URL, SOURCE_B_URL, SOURCE_C_URL),
                    FilterSetStore.getSetUrls(context, SAVED_SET_NAME));
            assertEquals(SAVED_SET_NAME, FilterSetStore.getActiveProfile(context));
        }
    }

    @Test(timeout = 120_000)
    public void namedApplyRollbackKeepsActiveSetAndProtectionApplyUntilRetry() throws Exception {
        Set<String> all = setOf(SOURCE_A_URL, SOURCE_B_URL, SOURCE_C_URL);
        Set<String> target = setOf(SOURCE_C_URL);
        FilterSetStore.saveSet(context, SAVED_SET_NAME, target);
        AppDatabase database = AppDatabase.getInstance(context);

        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            navigateToSources(scenario);
            HomeActivity activity = waitForHomeActivity();
            assertAccessibilityText("Filter set proof Alpha");
            applySelectionDirectly(all);
            assertPendingProtectionAction(scenario);

            clickToolbarAction(activity, R.id.action_hosts_save_filter_set);
            setEditableAccessibilityText(RENAMED_SET_NAME);
            clickAccessibilityText(context.getString(R.string.button_save));
            waitForSavedSet(RENAMED_SET_NAME, all);
            waitForDiskIoIdle();
            assertEquals(RENAMED_SET_NAME, FilterSetStore.getActiveProfile(context));
            assertPendingProtectionAction(scenario);

            // Abort the second rule write only after its sibling was updated in this transaction.
            String ids = "(" + SOURCE_A_ID + "," + SOURCE_B_ID + ")";
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "CREATE TRIGGER fail_named_apply BEFORE UPDATE OF enabled ON hosts_lists "
                            + "WHEN OLD.source_id IN " + ids + " AND NEW.enabled = 0 AND EXISTS "
                            + "(SELECT 1 FROM hosts_lists WHERE source_id IN " + ids
                            + " AND source_id != OLD.source_id AND enabled = 0) "
                            + "BEGIN SELECT RAISE(ABORT, 'named apply rollback'); END");
            try {
                clickToolbarAction(activity, R.id.action_hosts_apply_filter_set);
                clickAccessibilityText(SAVED_SET_NAME);
                assertAccessibilityText(context.getString(
                        R.string.filter_set_apply_preview_title, SAVED_SET_NAME));
                clickAccessibilityText(context.getString(R.string.checkbox_list_context_apply));
                assertAccessibilityText(context.getString(R.string.notification_configuration_failed));
                scenario.onActivity(home -> {
                    TextView message = home.findViewById(R.id.filter_set_apply_message);
                    assertTrue(message.isShown());
                    assertEquals(context.getString(R.string.notification_configuration_failed),
                            message.getText().toString());
                    assertTrue(home.findViewById(R.id.filter_set_apply_retry).isShown());
                });
                assertEquals(all, database.hostsSourceDao().getEnabled().stream()
                        .map(HostsSource::getUrl).collect(Collectors.toSet()));
                for (int id : new int[]{SOURCE_A_ID, SOURCE_B_ID, SOURCE_C_ID}) {
                    assertEquals(1, countListRowsWithEnabled(id, true));
                }
                assertEquals(RENAMED_SET_NAME, FilterSetStore.getActiveProfile(context));
                assertPendingProtectionAction(scenario);
            } finally {
                database.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER fail_named_apply");
            }

            scenario.onActivity(home ->
                    assertTrue(home.findViewById(R.id.filter_set_apply_retry).performClick()));
            waitForDiskIoIdle();
            assertEquals(target, database.hostsSourceDao().getEnabled().stream()
                    .map(HostsSource::getUrl).collect(Collectors.toSet()));
            assertEquals(1, countListRowsWithEnabled(SOURCE_A_ID, false));
            assertEquals(1, countListRowsWithEnabled(SOURCE_B_ID, false));
            assertEquals(1, countListRowsWithEnabled(SOURCE_C_ID, true));
            assertEquals(SAVED_SET_NAME, FilterSetStore.getActiveProfile(context));
            scenario.onActivity(home -> assertEquals(View.GONE,
                    home.findViewById(R.id.filter_set_apply_status).getVisibility()));
            assertPendingProtectionAction(scenario);
        }
    }

    private void assertPendingProtectionAction(ActivityScenario<HomeActivity> scenario) throws Exception {
        assertAccessibilityText(context.getString(R.string.notification_configuration_changed));
        scenario.onActivity(home -> {
            TextView action = home.findViewById(com.google.android.material.R.id.snackbar_action);
            assertNotNull("Missing protection Apply action", action);
            assertTrue(action.isShown() && action.isEnabled() && action.isClickable());
            assertEquals(context.getString(R.string.notification_configuration_changed_action),
                    action.getText().toString());
        });
    }

    @Test(timeout = 120_000)
    public void namedApplyRetryRefusesCaseOnlyRenameInManage() throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            HomeActivity activity = showFailedNamedRetry(scenario);
            clickToolbarAction(activity, R.id.action_hosts_manage_filter_sets);
            clickAccessibilityText(SAVED_SET_NAME);
            clickAccessibilityText(context.getString(R.string.filter_set_rename));
            setEditableAccessibilityText("Travel PACK");
            clickAccessibilityText(context.getString(R.string.filter_set_rename));
            assertAccessibilityText("Filter set proof Alpha");
            assertTrue(FilterSetStore.getSetNames(context).contains("Travel PACK"));

            clickNamedRetry(scenario);
            assertNamedRetryRefused(scenario, R.string.filter_set_missing);
        }
    }

    @Test(timeout = 120_000)
    public void namedApplyRetryRefusesDeletedSetInManage() throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            HomeActivity activity = showFailedNamedRetry(scenario);
            clickToolbarAction(activity, R.id.action_hosts_manage_filter_sets);
            clickAccessibilityText(SAVED_SET_NAME);
            clickAccessibilityText(context.getString(R.string.filter_set_delete));
            assertAccessibilityText(context.getString(R.string.filter_set_delete_title));
            clickAccessibilityText(context.getString(R.string.filter_set_delete));
            waitForDeletedSet(SAVED_SET_NAME);

            clickNamedRetry(scenario);
            assertNamedRetryRefused(scenario, R.string.filter_set_missing);
        }
    }

    @Test(timeout = 120_000)
    public void namedApplyRetryRefusesReplacementWithSameNameAndUrls() throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            showFailedNamedRetry(scenario);
            assertTrue(FilterSetStore.deleteSet(context, SAVED_SET_NAME));
            FilterSetStore.saveSet(context, SAVED_SET_NAME, setOf(SOURCE_C_URL));

            clickNamedRetry(scenario);
            assertNamedRetryRefused(scenario, R.string.filter_set_missing);
        }
    }

    @Test(timeout = 120_000)
    public void namedApplyRetryRefusesUrlsChangedWhileQueued() throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            showFailedNamedRetry(scenario);
            CountDownLatch retrySubmitted = new CountDownLatch(1);
            FutureTask<Void> edit = new FutureTask<>(() -> {
                assertTrue(retrySubmitted.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                FilterSetStore.saveSet(context, SAVED_SET_NAME, setOf(SOURCE_B_URL));
                return null;
            });
            AppExecutors.getInstance().diskIO().execute(edit);
            try {
                clickNamedRetry(scenario);
            } finally {
                retrySubmitted.countDown();
            }
            edit.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            assertNamedRetryRefused(scenario, R.string.filter_set_changed_since_preview);
        }
    }

    private HomeActivity showFailedNamedRetry(ActivityScenario<HomeActivity> scenario) throws Exception {
        FilterSetStore.savePresetProfile(context, FilterSetStore.PROFILE_SAFE,
                setOf(SOURCE_A_URL, SOURCE_B_URL));
        FilterSetStore.saveSet(context, SAVED_SET_NAME, setOf(SOURCE_C_URL));
        navigateToSources(scenario);
        HomeActivity activity = waitForHomeActivity();
        assertAccessibilityText("Filter set proof Alpha");
        AppDatabase db = AppDatabase.getInstance(context);
        db.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER fail_named_retry BEFORE UPDATE OF enabled ON hosts_sources "
                        + "BEGIN SELECT RAISE(ABORT, 'show named retry'); END");
        try {
            clickToolbarAction(activity, R.id.action_hosts_apply_filter_set);
            clickAccessibilityText(SAVED_SET_NAME);
            assertAccessibilityText(context.getString(R.string.filter_set_apply_preview_title, SAVED_SET_NAME));
            clickAccessibilityText(context.getString(R.string.checkbox_list_context_apply));
            assertAccessibilityText(context.getString(R.string.notification_configuration_failed));
        } finally {
            db.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER fail_named_retry");
        }
        return activity;
    }

    private static void clickNamedRetry(ActivityScenario<HomeActivity> scenario) {
        scenario.onActivity(home -> {
            View retry = home.findViewById(R.id.filter_set_apply_retry);
            assertTrue(retry.isShown() && retry.performClick());
        });
    }

    private void assertNamedRetryRefused(ActivityScenario<HomeActivity> scenario, int expectedMessage)
            throws Exception {
        waitForDiskIoIdle();
        assertAccessibilityText(context.getString(expectedMessage));
        scenario.onActivity(home -> {
            TextView message = home.findViewById(R.id.filter_set_apply_message);
            assertTrue(message.isShown());
            assertEquals(context.getString(expectedMessage), message.getText().toString());
            assertFalse(home.findViewById(R.id.filter_set_apply_retry).isShown());
        });
        assertEquals(setOf(SOURCE_A_URL, SOURCE_B_URL), AppDatabase.getInstance(context).hostsSourceDao()
                .getEnabled().stream().map(HostsSource::getUrl).collect(Collectors.toSet()));
        assertEquals(1, countListRowsWithEnabled(SOURCE_A_ID, true));
        assertEquals(1, countListRowsWithEnabled(SOURCE_B_ID, true));
        assertEquals(1, countListRowsWithEnabled(SOURCE_C_ID, false));
        assertEquals(FilterSetStore.PROFILE_SAFE, FilterSetStore.getActiveProfile(context));
    }

    @Test(timeout = 120_000)
    public void scheduleSavedFilterSetDailyPersistsScheduleAndEnqueuesWorker() throws Exception {
        FilterSetStore.saveSet(this.context, SAVED_SET_NAME, setOf(SOURCE_A_URL, SOURCE_B_URL));

        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        navigateToSources(scenario);
        HomeActivity homeActivity = waitForHomeActivity();
        waitForSourceRowsLoaded();

        clickToolbarAction(homeActivity, R.id.action_hosts_schedule_filter_set);
        clickAccessibilityText(SAVED_SET_NAME);
        clickAccessibilityText(this.context.getString(R.string.filter_set_schedule_daily));
        clickAccessibilityText(this.context.getString(android.R.string.ok));

        waitForSchedule(SAVED_SET_NAME, FilterSetStore.SCHEDULE_DAILY);
        assertEquals(1, activeWork(this.context, FilterSetUpdateService.WORK_NAME).size());
    }

    @Test(timeout = 120_000)
    public void manageFilterSetsRenameValidationPersistsThenDeleteRemovesSet()
            throws Exception {
        Set<String> savedUrls = setOf(SOURCE_A_URL, SOURCE_B_URL);
        FilterSetStore.savePresetProfile(this.context,
                FilterSetStore.PROFILE_SAFE, setOf(SOURCE_C_URL));
        FilterSetStore.saveSet(this.context, SAVED_SET_NAME, savedUrls);
        FilterSetStore.setSchedule(this.context,
                SAVED_SET_NAME, FilterSetStore.SCHEDULE_WEEKLY, 2, 4, 30);
        FilterSetStore.setActiveProfile(this.context, SAVED_SET_NAME);

        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        navigateToSources(scenario);
        HomeActivity homeActivity = waitForHomeActivity();
        waitForSourceRowsLoaded();

        clickToolbarAction(homeActivity, R.id.action_hosts_manage_filter_sets);
        assertAccessibilityText(this.context.getString(R.string.filter_set_manage_title));
        assertAccessibilityText(SAVED_SET_NAME);
        assertAccessibilityTextNotVisible(this.context.getString(R.string.filter_set_manage_title),
                FilterSetStore.PROFILE_SAFE);

        clickAccessibilityText(SAVED_SET_NAME);
        assertAccessibilityText(
                this.context.getString(R.string.filter_set_manage_actions_title, SAVED_SET_NAME));
        clickAccessibilityText(this.context.getString(R.string.filter_set_rename));
        assertAccessibilityText(this.context.getString(R.string.filter_set_rename_title));

        setEditableAccessibilityText(FilterSetStore.PROFILE_SAFE);
        clickAccessibilityText(this.context.getString(R.string.filter_set_rename));
        assertAccessibilityText(this.context.getString(R.string.filter_set_name_reserved));
        assertTrue(FilterSetStore.hasSet(this.context, SAVED_SET_NAME));
        assertFalse(FilterSetStore.hasSet(this.context, RENAMED_SET_NAME));

        setEditableAccessibilityText(RENAMED_SET_NAME);
        clickAccessibilityText(this.context.getString(R.string.filter_set_rename));
        waitForRenamedSet(SAVED_SET_NAME, RENAMED_SET_NAME, savedUrls);
        assertEquals(RENAMED_SET_NAME, FilterSetStore.getActiveProfile(this.context));
        assertEquals(FilterSetStore.SCHEDULE_WEEKLY,
                FilterSetStore.getSchedule(this.context, RENAMED_SET_NAME));

        clickToolbarAction(homeActivity, R.id.action_hosts_manage_filter_sets);
        assertAccessibilityText(this.context.getString(R.string.filter_set_manage_title));
        assertAccessibilityText(RENAMED_SET_NAME);
        assertAccessibilityTextNotVisible(this.context.getString(R.string.filter_set_manage_title),
                SAVED_SET_NAME);

        clickAccessibilityText(RENAMED_SET_NAME);
        clickAccessibilityText(this.context.getString(R.string.filter_set_delete));
        assertAccessibilityText(this.context.getString(R.string.filter_set_delete_title));
        assertAccessibilityText(
                this.context.getString(R.string.filter_set_delete_message, RENAMED_SET_NAME));

        clickAccessibilityText(this.context.getString(R.string.filter_set_delete));
        waitForDeletedSet(RENAMED_SET_NAME);
        assertEquals(FilterSetStore.PROFILE_CUSTOM, FilterSetStore.getActiveProfile(this.context));
        assertTrue(FilterSetStore.hasSet(this.context, FilterSetStore.PROFILE_SAFE));
        assertNoManageableFilterSets();
    }

    private static void navigateToSources(ActivityScenario<HomeActivity> scenario) {
        scenario.onActivity(activity -> activity.navigateTo(R.id.nav_sources));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void clickToolbarAction(Activity activity, int menuItemId) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            MaterialToolbar toolbar = activity.findViewById(R.id.hosts_sources_toolbar);
            assertNotNull("Expected Sources toolbar.", toolbar);
            assertTrue("Expected Sources toolbar action to be handled.",
                    toolbar.getMenu().performIdentifierAction(menuItemId, 0));
        });
    }

    private static HomeActivity waitForHomeActivity() {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<Activity> resumed = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (activity instanceof HomeActivity) {
                        resumed.set(activity);
                        return;
                    }
                }
            });
            Activity activity = resumed.get();
            if (activity instanceof HomeActivity) {
                return (HomeActivity) activity;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for HomeActivity.");
    }

    private void waitForSourceRowsLoaded() {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            Optional<HostsSource> source = AppDatabase.getInstance(this.context)
                    .hostsSourceDao()
                    .getByUrl(SOURCE_A_URL);
            if (source.isPresent()) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Seeded source rows were not available to the Sources screen.");
    }

    private void waitForSavedSet(String name, Set<String> expectedUrls) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (FilterSetStore.hasSet(this.context, name)
                    && FilterSetStore.getSetUrls(this.context, name).equals(expectedUrls)) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Saved filter set did not contain expected URLs.");
    }

    private void waitForRenamedSet(String oldName, String newName, Set<String> expectedUrls) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (!FilterSetStore.hasSet(this.context, oldName)
                    && FilterSetStore.hasSet(this.context, newName)
                    && FilterSetStore.getSetUrls(this.context, newName).equals(expectedUrls)) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Filter set rename did not persist expected URLs.");
    }

    private void waitForDeletedSet(String name) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (!FilterSetStore.hasSet(this.context, name)) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Filter set was not deleted: " + name);
    }

    private void assertNoManageableFilterSets() {
        Set<String> names = new HashSet<>(FilterSetStore.getSetNames(this.context));
        names.removeIf(FilterSetStore::isReservedSetName);
        assertTrue("Expected no manageable user filter sets, found " + names, names.isEmpty());
    }

    private void waitForSchedule(String name, int expectedSchedule) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (FilterSetStore.getSchedule(this.context, name) == expectedSchedule) {
                return;
            }
            SystemClock.sleep(100);
        }
        assertEquals(expectedSchedule, FilterSetStore.getSchedule(this.context, name));
    }

    private void waitForSourceEnabled(int sourceId, boolean expectedEnabled) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            HostsSource source = AppDatabase.getInstance(this.context)
                    .hostsSourceDao()
                    .getById(sourceId)
                    .orElseThrow();
            if (source.isEnabled() == expectedEnabled) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Source " + sourceId
                + " did not become enabled=" + expectedEnabled);
    }

    private void waitForListRowsEnabled(int sourceId, boolean expectedEnabled) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            int mismatch = countListRowsWithEnabled(sourceId, !expectedEnabled);
            if (mismatch == 0 && countListRowsWithEnabled(sourceId, expectedEnabled) > 0) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("List rows for source " + sourceId
                + " did not become enabled=" + expectedEnabled);
    }

    private int countListRowsWithEnabled(int sourceId, boolean enabled) {
        try (android.database.Cursor cursor = AppDatabase.getInstance(this.context)
                .getOpenHelper()
                .getReadableDatabase()
                .query("SELECT COUNT(*) FROM hosts_lists WHERE source_id = ? AND enabled = ?",
                        new Object[]{sourceId, enabled ? 1 : 0})) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }

    private void applySelectionDirectly(Set<String> enabledUrls) {
        runDatabaseWork(this.context, database ->
                database.hostsSourceDao().applySourceSelections(enabledUrls));
    }

    private static void assertAccessibilityText(String expectedText) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .getRootInActiveWindow();
            try {
                if (root != null && containsText(root, expectedText)) {
                    return;
                }
            } finally {
                if (root != null) {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Text was not visible: " + expectedText);
    }

    private static void assertAccessibilityTextNotVisible(String expectedText,
                                                         String unexpectedText) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .getRootInActiveWindow();
            try {
                if (root != null && containsText(root, expectedText)) {
                    AccessibilityNodeInfo node = findText(root, unexpectedText);
                    if (node != null) {
                        node.recycle();
                        throw new AssertionError("Text was unexpectedly visible: " + unexpectedText);
                    }
                    return;
                }
            } finally {
                if (root != null) {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Expected window was not observed: " + expectedText);
    }

    private static void clickAccessibilityText(String expectedText) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .getRootInActiveWindow();
            try {
                AccessibilityNodeInfo node = root == null ? null : findText(root, expectedText);
                if (node != null) {
                    try {
                        if (clickNodeOrParent(node)) {
                            return;
                        }
                    } finally {
                        node.recycle();
                    }
                }
            } finally {
                if (root != null) {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Text was not clickable: " + expectedText);
    }

    private static void setEditableAccessibilityText(String value) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .getRootInActiveWindow();
            try {
                AccessibilityNodeInfo node = root == null ? null : findEditable(root);
                if (node != null) {
                    try {
                        Bundle arguments = new Bundle();
                        arguments.putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                value);
                        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                                arguments)) {
                            return;
                        }
                    } finally {
                        node.recycle();
                    }
                }
            } finally {
                if (root != null) {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Editable dialog field was not available.");
    }

    private static boolean containsText(AccessibilityNodeInfo node, String expectedText) {
        if (nodeTextContains(node, expectedText)) {
            return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            try {
                if (containsText(child, expectedText)) {
                    return true;
                }
            } finally {
                child.recycle();
            }
        }
        return false;
    }

    private static AccessibilityNodeInfo findText(
            AccessibilityNodeInfo node,
            String expectedText) {
        if (nodeTextMatches(node, expectedText)) {
            return AccessibilityNodeInfo.obtain(node);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            try {
                AccessibilityNodeInfo result = findText(child, expectedText);
                if (result != null) {
                    return result;
                }
            } finally {
                child.recycle();
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo findEditable(AccessibilityNodeInfo node) {
        if (node.isEditable()) {
            return AccessibilityNodeInfo.obtain(node);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            try {
                AccessibilityNodeInfo result = findEditable(child);
                if (result != null) {
                    return result;
                }
            } finally {
                child.recycle();
            }
        }
        return null;
    }

    private static boolean nodeTextMatches(AccessibilityNodeInfo node, String expectedText) {
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        return (text != null && expectedText.contentEquals(text))
                || (description != null && expectedText.contentEquals(description));
    }

    private static boolean nodeTextContains(AccessibilityNodeInfo node, String expectedText) {
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        return (text != null && text.toString().contains(expectedText))
                || (description != null && description.toString().contains(expectedText));
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain(node);
        try {
            while (current != null) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        || (current.isClickable()
                        && current.performAction(AccessibilityNodeInfo.ACTION_CLICK))) {
                    return true;
                }
                if (tapNodeCenter(current)) {
                    return true;
                }
                AccessibilityNodeInfo parent = current.getParent();
                current.recycle();
                current = parent;
            }
            return false;
        } finally {
            if (current != null) {
                current.recycle();
            }
        }
    }

    private static boolean tapNodeCenter(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.isEmpty()) {
            return false;
        }
        long downTime = SystemClock.uptimeMillis();
        float x = bounds.centerX();
        float y = bounds.centerY();
        InstrumentationRegistry.getInstrumentation().sendPointerSync(MotionEvent.obtain(
                downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0));
        InstrumentationRegistry.getInstrumentation().sendPointerSync(MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
        return true;
    }

    private static void seedSources(Context context) {
        runDatabaseWork(context, database -> {
            database.hostsSourceDao().insert(seedSource(
                    SOURCE_A_ID, "Filter set proof Alpha", SOURCE_A_URL, true));
            database.hostsSourceDao().insert(seedSource(
                    SOURCE_B_ID, "Filter set proof Beta", SOURCE_B_URL, true));
            database.hostsSourceDao().insert(seedSource(
                    SOURCE_C_ID, "Filter set proof Gamma", SOURCE_C_URL, false));
            database.hostsListItemDao().insert(seedItem(
                    SOURCE_A_ID, "filter-set-alpha.example", true));
            database.hostsListItemDao().insert(seedItem(
                    SOURCE_B_ID, "filter-set-beta.example", true));
            database.hostsListItemDao().insert(seedItem(
                    SOURCE_C_ID, "filter-set-gamma.example", false));
        });
    }

    private static HostsSource seedSource(int id, String label, String url, boolean enabled) {
        HostsSource source = new HostsSource();
        source.setId(id);
        source.setLabel(label);
        source.setUrl(url);
        source.setEnabled(enabled);
        source.setSize(1);
        source.setActiveRuleCount(enabled ? 1 : 0);
        source.setBlockedCount(enabled ? 1 : 0);
        source.setBlockedExactCount(enabled ? 1 : 0);
        return source;
    }

    private static HostListItem seedItem(int sourceId, String host, boolean enabled) {
        HostListItem item = new HostListItem();
        item.setHost(host);
        item.setType(BLOCKED);
        item.setKind(RuleKind.EXACT);
        item.setEnabled(enabled);
        item.setSourceId(sourceId);
        item.setGeneration(0);
        return item;
    }

    private static void resetSources(Context context) {
        runDatabaseWork(context, database -> {
            database.getOpenHelper().getWritableDatabase().execSQL("DELETE FROM hosts_lists");
            database.hostEntryDao().clear();
            database.hostEntryDao().clearRootExport();
            database.hostsSourceDao().deleteAll();
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT OR REPLACE INTO hosts_meta (id, active_generation) VALUES (0, 0)");
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT OR REPLACE INTO hosts_stats "
                            + "(id, blocked_count, blocked_exact_count, allowed_count, "
                            + "redirected_count, active_rule_count) VALUES (0, 0, 0, 0, 0, 0)");
        });
    }

    private static void clearFilterSets(Context context) {
        if (!context.getSharedPreferences(FILTER_SETS_PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()) {
            throw new AssertionError("Failed to clear filter set preferences.");
        }
    }

    private static void resetWorkManager(Context context) {
        try {
            WorkManager workManager = WorkManager.getInstance(context);
            workManager.cancelAllWork().getResult().get(5, TimeUnit.SECONDS);
            workManager.pruneWork().getResult().get(5, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new AssertionError("Failed to reset WorkManager.", exception);
        }
    }

    private static List<WorkInfo> activeWork(Context context, String workName) throws Exception {
        return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(workName)
                .get(5, TimeUnit.SECONDS)
                .stream()
                .filter(info -> !info.getState().isFinished())
                .collect(Collectors.toList());
    }

    private static void runDatabaseWork(Context context, DatabaseWork work) {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> future = executor.submit(() -> work.run(AppDatabase.getInstance(context)));
        try {
            future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            throw new AssertionError("Database fixture work failed.", exception);
        } finally {
            executor.shutdownNow();
        }
    }

    private static void waitForDiskIoIdle() {
        CountDownLatch latch = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(latch::countDown);
        try {
            if (!latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw new AssertionError("Timed out waiting for app disk executor to become idle.");
            }
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for app disk executor.",
                    interruptedException);
        }
    }

    private static void finishResumedActivities() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                activity.finish();
            }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static Set<String> setOf(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    private interface DatabaseWork {
        void run(AppDatabase database);
    }
}
