package org.adaway.ui.source;

import static org.adaway.ui.hosts.FilterSetStore.SCHEDULE_WEEKLY;
import static org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import android.widget.PopupMenu;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.work.WorkManager;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputEditText;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.ListType;
import org.adaway.db.entity.RuleKind;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.home.HomeActivity;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

@RunWith(AndroidJUnit4.class)
public class SourceEditAddEditInstrumentedTest {
    private static final int TIMEOUT_MS = 10_000;
    private static final String ADD_LABEL = "Custom add proof source";
    private static final String ADD_URL = "https://example.com/adaway-add-proof.txt";
    private static final String EDIT_LABEL = "Custom edited proof source";
    private static final String EDIT_URL = "https://example.com/adaway-edited-proof.txt";
    private static final String INVALID_URL = "http://example.com/not-secure.txt";
    private static final int DELETE_SOURCE_ID = 2210;
    private static final String DELETE_LABEL = "Custom delete proof source";
    private static final String DELETE_URL = "https://example.com/adaway-delete-proof.txt";

    private Context context;
    private AdAwayApplication application;
    private AdBlockModel previousAdBlockModel;
    private boolean adBlockModelInjected;
    private SourceModel sourceModel;
    private OkHttpClient previousHttpClient;

    @Before
    public void setUp() throws Exception {
        this.context = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(this.context, "set up source add edit");
        this.application = (AdAwayApplication) this.context.getApplicationContext();
        Field adBlockModel = adBlockModelField();
        this.previousAdBlockModel = (AdBlockModel) adBlockModel.get(this.application);
        adBlockModel.set(this.application, new InertAdBlockModel(this.context));
        this.adBlockModelInjected = true;
        AppDatabase.getInstance(this.context).getOpenHelper().getWritableDatabase();
        waitForDiskIoIdle();
        resetSources(this.context);
        this.sourceModel = ((AdAwayApplication) this.context).getSourceModel();
        Field client = SourceModel.class.getDeclaredField("cachedHttpClient");
        client.setAccessible(true);
        this.previousHttpClient = (OkHttpClient) client.get(this.sourceModel);
        client.set(this.sourceModel, new OkHttpClient.Builder().addInterceptor(chain ->
                new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(ResponseBody.create("0.0.0.0 ads.url-import.example\n",
                                MediaType.get("text/plain")))
                        .build()).build());
    }

    @After
    public void tearDown() throws Exception {
        finishResumedActivities();
        if (this.context != null) {
            waitForDiskIoIdle();
            if (this.adBlockModelInjected) {
                try (SourceOperationCoordinator.Lease ignored = awaitIdleOperation()) {
                    InstrumentedTestState.resetForPassiveRootUi(
                            this.context, "tear down source add edit");
                    resetSources(this.context);
                    if (this.sourceModel != null) {
                        Field client = SourceModel.class.getDeclaredField("cachedHttpClient");
                        client.setAccessible(true);
                        client.set(this.sourceModel, this.previousHttpClient);
                    }
                    adBlockModelField().set(this.application, this.previousAdBlockModel);
                    this.adBlockModelInjected = false;
                }
            } else {
                InstrumentedTestState.resetForPassiveRootUi(
                        this.context, "tear down source add edit");
                resetSources(this.context);
            }
        }
    }

    private SourceOperationCoordinator.Lease awaitIdleOperation() {
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            SourceOperationCoordinator.Lease lease =
                    this.application.getSourceOperations().tryAcquire();
            if (lease != null) {
                return lease;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Refusing to restore the real model while source work is active.");
    }

    private static Field adBlockModelField() throws Exception {
        Field field = AdAwayApplication.class.getDeclaredField("adBlockModel");
        field.setAccessible(true);
        return field;
    }

    @Test(timeout = 120_000)
    public void deletedBeforeLookupReturnsFromEditorWithoutRecreatingTheSource() throws Exception {
        seedDownloadedSource(this.context);
        CountDownLatch release = new CountDownLatch(1);
        holdDiskIo(release);
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            runDatabaseWork(this.context, db -> db.hostsSourceDao().delete(
                    db.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow()));
            release.countDown();
            awaitEditorClosed(scenario);
            waitForSourceMissing(DELETE_URL);
        } finally {
            release.countDown();
        }
    }

    @Test(timeout = 120_000)
    public void unchangedSourceScheduleKeepsLastRunButChangingTheTimeResetsIt() {
        String url = "https://example.org/last-run-guard";
        SharedPreferences prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE);
        String lastRun = SourceScheduleStore.KEY_LAST_RUN_PREFIX + url;
        try {
            SourceScheduleStore.save(context, url, SCHEDULE_WEEKLY, 6, 20, 45);
            prefs.edit().putLong(lastRun, 123456L).apply();
            SourceScheduleStore.save(context, url, SCHEDULE_WEEKLY, 6, 20, 45);
            assertEquals(123456L, prefs.getLong(lastRun, -1L));
            SourceScheduleStore.save(context, url, SCHEDULE_WEEKLY, 6, 20, 46);
            assertFalse(prefs.contains(lastRun));
        } finally {
            SourceScheduleStore.clear(context, url);
        }
    }

    @Test
    public void scheduleOnDraftAddressLeavesBothAddressesUntouchedWhenGoingBack() throws Exception {
        seedDownloadedSource(this.context);
        SharedPreferences prefs = this.context.getSharedPreferences(
                PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE);
        String savedKey = SourceScheduleStore.KEY_SCHEDULE_PREFIX + DELETE_URL;
        String draftKey = SourceScheduleStore.KEY_SCHEDULE_PREFIX + EDIT_URL;
        prefs.edit().putInt(savedKey, 2).remove(draftKey).commit();
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            scenario.onActivity(owner -> {
                ((TextView) owner.findViewById(R.id.location_edit_text)).setText(EDIT_URL);
                dispatchEditorAction(owner, R.id.auto_update_action);
            });
            AtomicReference<CharSequence> message = new AtomicReference<>();
            scenario.onActivity(owner -> message.set(
                    ((TextView) owner.findViewById(R.id.location_edit_text)).getError()));
            if (message.get() == null) {
                // If the old schedule picker opened for the draft, complete its shortest write.
                clickAccessibilityText(this.context.getString(R.string.filter_set_schedule_off));
            }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    android.view.KeyEvent.KEYCODE_BACK);
            awaitEditorClosed(scenario);
            assertEquals(2, prefs.getInt(savedKey, -1));
            assertFalse("Back must not leave a schedule under an unsaved URL", prefs.contains(draftKey));
            assertEquals(this.context.getString(R.string.source_edit_schedule_save_first),
                    String.valueOf(message.get()));
            assertEquals(DELETE_SOURCE_ID, waitForSource(DELETE_URL).getId());
            waitForSourceMissing(EDIT_URL);
        } finally {
            prefs.edit().remove(savedKey).remove(draftKey).commit();
        }
    }

    @Test(timeout = 120_000)
    public void savingNewAddressThenChangingScheduleOnlyWritesForSavedSource() throws Exception {
        seedDownloadedSource(this.context);
        SharedPreferences prefs = this.context.getSharedPreferences(
                PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE);
        String oldKey = SourceScheduleStore.KEY_SCHEDULE_PREFIX + DELETE_URL;
        String newKey = SourceScheduleStore.KEY_SCHEDULE_PREFIX + EDIT_URL;
        prefs.edit().putInt(oldKey, 2).remove(newKey).commit();
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try {
            try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
                SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
                waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
                saveSource(activity, EDIT_LABEL, EDIT_URL);
                awaitEditorClosed(scenario);
            }
            assertEquals(DELETE_SOURCE_ID, waitForSource(EDIT_URL).getId());
            assertFalse(prefs.contains(oldKey));
            assertFalse(prefs.contains(newKey));
            try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
                waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.location_edit_text, EDIT_URL);
                scenario.onActivity(owner -> dispatchEditorAction(owner, R.id.auto_update_action));
                clickAccessibilityText(this.context.getString(R.string.filter_set_schedule_off));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(0, prefs.getInt(newKey, -1));
                assertFalse(prefs.contains(oldKey));
            }
        } finally {
            SharedPreferences.Editor cleanup = prefs.edit().remove(oldKey);
            for (String prefix : new String[]{SourceScheduleStore.KEY_SCHEDULE_PREFIX,
                    SourceScheduleStore.KEY_WEEKDAY_PREFIX, SourceScheduleStore.KEY_HOUR_PREFIX,
                    SourceScheduleStore.KEY_MINUTE_PREFIX, SourceScheduleStore.KEY_LAST_RUN_PREFIX}) {
                cleanup.remove(prefix + EDIT_URL);
            }
            cleanup.commit();
        }
    }

    @Test(timeout = 120_000)
    public void refusedDocumentGrantKeepsPreviousFileAndAllowsReturningToUrl() throws Exception {
        seedDownloadedSource(this.context);
        String original = "content://org.adaway.test/saved-file";
        runDatabaseWork(this.context, db -> {
            HostsSource source = db.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow();
            source.setUrl(original);
            db.hostsSourceDao().update(source);
        });
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        IntentFilter picker = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.addDataType("*/*");
        Intent denied = new Intent().setData(Uri.parse("content://org.adaway.test/no-read-grant"));
        Instrumentation.ActivityMonitor monitor = inst.addMonitor(picker,
                new Instrumentation.ActivityResult(Activity.RESULT_OK, denied), true);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.file_location_text_view, original);
            scenario.onActivity(owner -> owner.findViewById(R.id.file_location_text_view).performClick());
            inst.waitForIdleSync();
            assertEquals(1, monitor.getHits());
            scenario.onActivity(owner -> {
                TextView file = owner.findViewById(R.id.file_location_text_view);
                assertEquals(original, file.getText().toString());
                assertEquals(owner.getString(R.string.source_edit_file_grant_denied),
                        String.valueOf(file.getError()));
                owner.findViewById(R.id.url_button).performClick();
                ((TextView) owner.findViewById(R.id.location_edit_text)).setText(EDIT_URL);
                owner.findViewById(R.id.file_button).performClick();
            });
            inst.waitForIdleSync();
            assertEquals(2, monitor.getHits());
            scenario.onActivity(owner -> owner.findViewById(R.id.url_button).performClick());
            assertFieldText(activity, R.id.location_edit_text, EDIT_URL);
            assertEquals(DELETE_SOURCE_ID, waitForSource(original).getId());
        } finally {
            inst.removeMonitor(monitor);
        }
    }

    @Test(timeout = 120_000)
    public void advertisedDocumentGrantDeniedOnSaveKeepsDraftAndAllowsUrlRetry() throws Exception {
        seedDownloadedSource(this.context);
        Uri file = ungrantedDocument();
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor monitor = advertiseDocumentGrant(inst, file);
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        String save = this.context.getString(R.string.checkbox_list_context_apply);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            scenario.onActivity(owner -> {
                ((TextView) owner.findViewById(R.id.labelEditText)).setText(EDIT_LABEL);
                owner.findViewById(R.id.file_button).performClick();
            });
            waitForFieldText(activity, R.id.file_location_text_view, file.toString());
            assertEquals(1, monitor.getHits());
            scenario.onActivity(owner -> assertNull(
                    ((TextView) owner.findViewById(R.id.file_location_text_view)).getError()));
            assertNoPersistedRead(file);
            saveAndAssertFileGrantDenied(scenario, file);
            assertFieldText(activity, R.id.labelEditText, EDIT_LABEL);
            var dao = AppDatabase.getInstance(this.context).hostsSourceDao();
            HostsSource original = dao.getById(DELETE_SOURCE_ID).orElseThrow();
            assertEquals(DELETE_URL, original.getUrl());
            assertEquals(DELETE_LABEL, original.getLabel());
            assertEquals("Denied Save must not add a source", 1, dao.getAll().size());
            assertEquals("Denied Save must keep downloaded rules", 1,
                    countListRowsForSource(DELETE_SOURCE_ID));
            assertNoSourceRefresh();

            scenario.onActivity(owner -> owner.findViewById(R.id.url_button).performClick());
            assertFieldText(activity, R.id.location_edit_text, DELETE_URL);
            clickAccessibilityText(save);
            awaitEditorClosed(scenario);
            HostsSource recovered = waitForSource(DELETE_URL);
            assertEquals(DELETE_SOURCE_ID, recovered.getId());
            assertEquals(EDIT_LABEL, recovered.getLabel());
        } finally {
            inst.removeMonitor(monitor);
        }
    }

    @Test(timeout = 120_000)
    public void renamingRestoredFileWithoutGrantKeepsSourceAndRulesWithoutRefresh() throws Exception {
        Uri file = ungrantedDocument();
        seedDownloadedSource(this.context, file.toString());
        assertNoPersistedRead(file);
        var rules = AppDatabase.getInstance(this.context).hostsListItemDao();
        List<HostListItem> originalRules = rules.getAll();
        assertEquals(1, originalRules.size());
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.file_location_text_view,
                    file.toString());
            scenario.onActivity(owner ->
                    ((TextView) owner.findViewById(R.id.labelEditText)).setText(EDIT_LABEL));
            clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_apply));
            awaitEditorClosed(scenario);
        }
        HostsSource renamed = waitForSource(file.toString());
        assertEquals(DELETE_SOURCE_ID, renamed.getId());
        assertEquals(EDIT_LABEL, renamed.getLabel());
        assertEquals(originalRules, rules.getAll());
        assertNoPersistedRead(file);
        assertNoSourceRefresh();
    }

    @Test(timeout = 120_000)
    public void reselectingSameRestoredFileWithoutGrantStillDeniesSaveAfterRotation() throws Exception {
        Uri file = ungrantedDocument();
        seedDownloadedSource(this.context, file.toString());
        assertNoPersistedRead(file);
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor monitor = advertiseDocumentGrant(inst, file);
        Intent edit = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(edit)) {
            SourceEditActivity original = waitForActivity(SourceEditActivity.class);
            waitForFieldText(original, R.id.file_location_text_view, file.toString());
            assertEquals("Loading the saved file must not launch the picker", 0, monitor.getHits());
            scenario.onActivity(owner -> {
                ((TextView) owner.findViewById(R.id.labelEditText)).setText(EDIT_LABEL);
                assertTrue(owner.findViewById(R.id.file_location_text_view).performClick());
            });
            inst.waitForIdleSync();
            assertEquals(1, monitor.getHits());
            scenario.onActivity(owner -> assertNull(
                    ((TextView) owner.findViewById(R.id.file_location_text_view)).getError()));
            SourceEditActivity rotated = rotateEditor(original);
            waitForDiskIoIdle();
            inst.waitForIdleSync();
            assertFieldText(rotated, R.id.labelEditText, EDIT_LABEL);
            assertFieldText(rotated, R.id.file_location_text_view, file.toString());
            assertEquals("Rotation must not supply another picker result", 1, monitor.getHits());
            saveAndAssertFileGrantDenied(scenario, file);
            HostsSource unchanged = waitForSource(file.toString());
            assertEquals(DELETE_SOURCE_ID, unchanged.getId());
            assertEquals(DELETE_LABEL, unchanged.getLabel());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
            assertNoPersistedRead(file);
            assertNoSourceRefresh();
        } finally {
            inst.removeMonitor(monitor);
        }
    }

    private static Uri ungrantedDocument() {
        return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:adaway-ungranted-" + SystemClock.elapsedRealtimeNanos() + ".txt");
    }

    private static Instrumentation.ActivityMonitor advertiseDocumentGrant(Instrumentation inst,
                                                                         Uri file) throws Exception {
        // The intercepted result advertises a persistable grant but no OS picker issues one.
        Intent result = new Intent().setData(file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        IntentFilter picker = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.addDataType("*/*");
        return inst.addMonitor(picker, new Instrumentation.ActivityResult(Activity.RESULT_OK, result), true);
    }

    private void assertNoPersistedRead(Uri file) {
        assertTrue("Unexpected persisted read grant for " + file,
                this.context.getContentResolver().getPersistedUriPermissions().stream()
                        .noneMatch(p -> p.isReadPermission() && file.equals(p.getUri())));
    }

    private void assertNoSourceRefresh() throws Exception {
        WorkManager work = WorkManager.getInstance(this.context);
        assertTrue("Unexpected source refresh", work.getWorkInfosForUniqueWork(
                SourceUpdateService.WORK_NAME_NOW).get(5, TimeUnit.SECONDS).isEmpty());
        assertTrue("Unexpected unnamed refresh", work.getWorkInfosByTag(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class.getName())
                .get(5, TimeUnit.SECONDS).isEmpty());
    }

    private void saveAndAssertFileGrantDenied(ActivityScenario<SourceEditActivity> scenario,
                                              Uri file) throws Exception {
        scenario.onActivity(owner -> {
            TextView field = owner.findViewById(R.id.file_location_text_view);
            assertNull("Grant denial belongs to Save, not selection", field.getError());
            assertTrue(editorMenu(owner).findItem(R.id.apply_action).isEnabled());
        });
        clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_apply));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        waitForDiskIoIdle();
        scenario.onActivity(owner -> {
            TextView field = owner.findViewById(R.id.file_location_text_view);
            assertTrue(field.isShown() && field.isEnabled());
            assertEquals(owner.getString(R.string.source_edit_file_grant_denied),
                    String.valueOf(field.getError()));
            assertEquals(file.toString(), field.getText().toString());
            assertTrue(editorMenu(owner).findItem(R.id.apply_action).isEnabled());
        });
    }

    private static SourceEditActivity rotateEditor(SourceEditActivity original) throws Exception {
        boolean portrait = original.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
        int target = portrait ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                original.setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        do {
            SourceEditActivity current = waitForActivity(SourceEditActivity.class);
            if (current != original && current.getResources().getConfiguration().orientation == target) {
                return current;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Editor did not recreate in the requested orientation");
    }

    @Test(timeout = 120_000)
    public void existingAllowSourceLoadsCorrectlyAndLabelEditPreservesFormat() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource source = database.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow();
            source.setAllowEnabled(true);
            database.hostsSourceDao().update(source);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            scenario.onActivity(owner -> {
                assertTrue("Initial hydration must select the stored Allow format",
                        ((MaterialButton) owner.findViewById(R.id.allow_format_button)).isChecked());
                assertFalse(((MaterialButton) owner.findViewById(R.id.block_format_button))
                        .isChecked());
            });
            saveSource(activity, EDIT_LABEL, DELETE_URL);
            waitForSourceLabel(DELETE_URL, EDIT_LABEL);
            assertTrue(waitForSource(DELETE_URL).isAllowEnabled());
            assertEquals("Renaming must not clear downloaded rows", 1,
                    countListRowsForSource(DELETE_SOURCE_ID));
        }
    }

    @Test(timeout = 120_000)
    public void delayedReloadAfterRecreationPreservesUrlAndNewerDraftEdits() throws Exception {
        seedDownloadedSource(this.context);
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.labelEditText,
                    DELETE_LABEL);
            scenario.onActivity(activity -> {
                ((TextView) activity.findViewById(R.id.labelEditText)).setText(EDIT_LABEL);
                ((TextView) activity.findViewById(R.id.location_edit_text)).setText(EDIT_URL);
                activity.findViewById(R.id.allow_format_button).performClick();
            });
            holdDiskIo(release);
            scenario.recreate();
            SourceEditActivity restored = waitForActivity(SourceEditActivity.class);
            assertFieldText(restored, R.id.labelEditText, EDIT_LABEL);
            assertFieldText(restored, R.id.location_edit_text, EDIT_URL);
            scenario.onActivity(activity -> {
                assertTrue(((MaterialButton) activity.findViewById(R.id.allow_format_button))
                        .isChecked());
                ((TextView) activity.findViewById(R.id.labelEditText)).setText("Newer draft");
            });
            release.countDown();
            waitForDiskIoIdle();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFieldText(restored, R.id.labelEditText, "Newer draft");
            assertFieldText(restored, R.id.location_edit_text, EDIT_URL);
            assertEquals("Draft must not be saved by recreation", DELETE_LABEL,
                    waitForSource(DELETE_URL).getLabel());
        } finally {
            release.countDown();
        }
    }

    @Test(timeout = 120_000)
    public void recreationBeforeFirstLoadStillLoadsSource() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource source = database.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow();
            source.setAllowEnabled(true);
            database.hostsSourceDao().update(source);
        });
        CountDownLatch release = new CountDownLatch(1);
        holdDiskIo(release);
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(activity -> assertFalse(
                    activity.findViewById(R.id.labelEditText).isEnabled()));
            scenario.recreate();
            release.countDown();
            SourceEditActivity restored = waitForActivity(SourceEditActivity.class);
            waitForFieldText(restored, R.id.labelEditText, DELETE_LABEL);
            assertFieldText(restored, R.id.location_edit_text, DELETE_URL);
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.labelEditText).isEnabled());
                assertTrue(((MaterialButton) activity.findViewById(R.id.allow_format_button))
                        .isChecked());
            });
        } finally {
            release.countDown();
        }
    }

    @Test(timeout = 120_000)
    public void fileDraftAndRedirectFormatSurviveRecreationWithoutPicker() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource source = database.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow();
            source.setUrl("content://org.adaway.test/initial-hosts");
            database.hostsSourceDao().update(source);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        String draftFile = "content://org.adaway.test/draft-hosts";
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.labelEditText,
                    DELETE_LABEL);
            scenario.onActivity(activity -> {
                assertTrue("Initial load must select the stored File type",
                        ((MaterialButton) activity.findViewById(R.id.file_button)).isChecked());
                ((TextView) activity.findViewById(R.id.file_location_text_view)).setText(draftFile);
                ((MaterialCheckBox) activity.findViewById(R.id.redirected_hosts_checkbox))
                        .setChecked(true);
            });
            scenario.recreate();
            waitForDiskIoIdle();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFieldText(waitForActivity(SourceEditActivity.class),
                    R.id.file_location_text_view, draftFile);
            scenario.onActivity(activity -> {
                assertTrue(((MaterialButton) activity.findViewById(R.id.file_button)).isChecked());
                assertTrue(((MaterialCheckBox) activity.findViewById(R.id.redirected_hosts_checkbox))
                        .isChecked());
                assertFalse(activity.findViewById(R.id.location_edit_text).isEnabled());
                assertEquals(View.VISIBLE,
                        activity.findViewById(R.id.file_location_text_view).getVisibility());
            });
        }
    }

    @Test(timeout = 120_000)
    public void addDraftOverridesIntentPrefillAfterRecreation() throws Exception {
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.EXTRA_INITIAL_LABEL, ADD_LABEL)
                .putExtra(SourceEditActivity.EXTRA_INITIAL_URL, ADD_URL);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(activity -> {
                ((TextView) activity.findViewById(R.id.labelEditText)).setText(EDIT_LABEL);
                ((TextView) activity.findViewById(R.id.location_edit_text)).setText(EDIT_URL);
            });
            scenario.recreate();
            SourceEditActivity restored = waitForActivity(SourceEditActivity.class);
            assertFieldText(restored, R.id.labelEditText, EDIT_LABEL);
            assertFieldText(restored, R.id.location_edit_text, EDIT_URL);
            assertFalse(AppDatabase.getInstance(this.context).hostsSourceDao()
                    .getByUrl(EDIT_URL).isPresent());
        }
    }

    @Test(timeout = 120_000)
    public void pendingAddSurvivesRecreationAndRejectsRepeatedApply() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario =
                     ActivityScenario.launch(SourceEditActivity.class)) {
            SourceEditActivity original = waitForActivity(SourceEditActivity.class);
            SourceEditViewModel model = editorModel(scenario);
            holdDiskIo(release);
            saveSource(original, ADD_LABEL, ADD_URL);
            assertPendingEditor(scenario, model);
            scenario.onActivity(activity -> dispatchEditorAction(activity, R.id.apply_action));
            scenario.recreate();
            SourceEditActivity restored = waitForActivity(SourceEditActivity.class);
            assertPendingEditor(scenario, model);
            assertFieldText(restored, R.id.labelEditText, ADD_LABEL);
            assertFieldText(restored, R.id.location_edit_text, ADD_URL);
            scenario.onActivity(activity -> {
                dispatchEditorAction(activity, R.id.apply_action);
                // Exercise the retained owner's guard independently of the menu guard.
                HostsSource duplicate = new HostsSource();
                duplicate.setLabel(EDIT_LABEL);
                duplicate.setUrl(EDIT_URL);
                model.saveSource(-1, duplicate, false);
            });
            release.countDown();
            awaitEditorClosed(scenario);
            assertEquals(ADD_LABEL, waitForSource(ADD_URL).getLabel());
            assertFalse(AppDatabase.getInstance(this.context).hostsSourceDao()
                    .getByUrl(EDIT_URL).isPresent());
            assertMutationSucceeded(model);
        } finally {
            release.countDown();
            waitForDiskIoIdle();
        }
    }

    @Test(timeout = 120_000)
    public void pendingLabelSaveClosesRecreatedEditorAndPreservesAllowRules() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource source = database.hostsSourceDao().getById(DELETE_SOURCE_ID).orElseThrow();
            source.setAllowEnabled(true);
            database.hostsSourceDao().update(source);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            SourceEditActivity original = waitForActivity(SourceEditActivity.class);
            waitForFieldText(original, R.id.labelEditText, DELETE_LABEL);
            SourceEditViewModel model = editorModel(scenario);
            holdDiskIo(release);
            saveSource(original, EDIT_LABEL, DELETE_URL);
            scenario.recreate();
            assertPendingEditor(scenario, model);
            scenario.onActivity(activity -> {
                assertTrue(((MaterialButton) activity.findViewById(R.id.allow_format_button))
                        .isChecked());
                assertFalse(((MaterialButton) activity.findViewById(R.id.block_format_button))
                        .isChecked());
                dispatchEditorAction(activity, R.id.apply_action);
            });
            release.countDown();
            awaitEditorClosed(scenario);
            HostsSource saved = waitForSource(DELETE_URL);
            assertEquals(EDIT_LABEL, saved.getLabel());
            assertEquals(DELETE_SOURCE_ID, saved.getId());
            assertTrue(saved.isAllowEnabled());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
            assertMutationSucceeded(model);
        } finally {
            release.countDown();
            waitForDiskIoIdle();
        }
    }

    @Test(timeout = 120_000)
    public void pendingDeleteClosesRecreatedEditorWithoutResubmission() throws Exception {
        seedDownloadedSource(this.context);
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.labelEditText,
                    DELETE_LABEL);
            SourceEditViewModel model = editorModel(scenario);
            holdDiskIo(release);
            confirmEditorDelete();
            assertPendingEditor(scenario, model);
            scenario.recreate();
            assertPendingEditor(scenario, model);
            scenario.onActivity(activity -> {
                dispatchEditorAction(activity, R.id.apply_action);
                dispatchEditorAction(activity, R.id.delete_action);
                model.deleteSource(DELETE_SOURCE_ID);
            });
            release.countDown();
            awaitEditorClosed(scenario);
            waitForSourceMissing(DELETE_URL);
            assertEquals(0, countListRowsForSource(DELETE_SOURCE_ID));
            assertMutationSucceeded(model);
        } finally {
            release.countDown();
            waitForDiskIoIdle();
        }
    }

    @Test(timeout = 120_000)
    public void duplicateSaveErrorSurvivesStoppedOwnerAndRecreationThenRetries() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource other = new HostsSource();
            other.setLabel(ADD_LABEL);
            other.setUrl(ADD_URL);
            database.hostsSourceDao().insert(other);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            SourceEditActivity original = waitForActivity(SourceEditActivity.class);
            waitForFieldText(original, R.id.labelEditText, DELETE_LABEL);
            SourceEditViewModel model = editorModel(scenario);
            holdDiskIo(release);
            saveSource(original, EDIT_LABEL, ADD_URL);
            scenario.recreate();
            assertPendingEditor(scenario, model);
            scenario.moveToState(Lifecycle.State.CREATED);
            release.countDown();
            waitForDiskIoIdle();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    assertEquals(SourceEditViewModel.Status.DUPLICATE_URL,
                            model.getStatus().getValue()));
            scenario.moveToState(Lifecycle.State.RESUMED);
            assertRetryableEditor(scenario, R.string.source_edit_duplicate_url);
            scenario.recreate();
            waitForDiskIoIdle();
            assertRetryableEditor(scenario, R.string.source_edit_duplicate_url);
            SourceEditActivity restored = waitForActivity(SourceEditActivity.class);
            assertFieldText(restored, R.id.labelEditText, EDIT_LABEL);
            assertFieldText(restored, R.id.location_edit_text, ADD_URL);
            assertEquals(DELETE_LABEL, waitForSource(DELETE_URL).getLabel());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
            saveSource(restored, EDIT_LABEL, DELETE_URL);
            awaitEditorClosed(scenario);
            assertEquals(EDIT_LABEL, waitForSource(DELETE_URL).getLabel());
            assertEquals(ADD_LABEL, waitForSource(ADD_URL).getLabel());
            assertMutationSucceeded(model);
        } finally {
            release.countDown();
            waitForDiskIoIdle();
        }
    }

    @Test(timeout = 120_000)
    public void failedDeleteSurvivesRecreationAndAllowsConfirmedRetry() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> database.getOpenHelper().getWritableDatabase()
                .execSQL("CREATE TRIGGER editor_delete_failure BEFORE DELETE ON hosts_sources "
                        + "WHEN OLD.id = " + DELETE_SOURCE_ID
                        + " BEGIN SELECT RAISE(ABORT, 'editor delete test'); END"));
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch release = new CountDownLatch(1);
        try (ActivityScenario<SourceEditActivity> scenario = ActivityScenario.launch(intent)) {
            waitForFieldText(waitForActivity(SourceEditActivity.class), R.id.labelEditText,
                    DELETE_LABEL);
            SourceEditViewModel model = editorModel(scenario);
            holdDiskIo(release);
            confirmEditorDelete();
            scenario.recreate();
            assertPendingEditor(scenario, model);
            release.countDown();
            waitForDiskIoIdle();
            assertRetryableEditor(scenario, R.string.source_edit_save_failed);
            scenario.recreate();
            waitForDiskIoIdle();
            assertRetryableEditor(scenario, R.string.source_edit_save_failed);
            assertEquals(DELETE_SOURCE_ID, waitForSource(DELETE_URL).getId());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
            runDatabaseWork(this.context, database -> database.getOpenHelper()
                    .getWritableDatabase().execSQL("DROP TRIGGER editor_delete_failure"));
            confirmEditorDelete();
            awaitEditorClosed(scenario);
            waitForSourceMissing(DELETE_URL);
            assertMutationSucceeded(model);
        } finally {
            release.countDown();
            waitForDiskIoIdle();
            runDatabaseWork(this.context, database -> database.getOpenHelper()
                    .getWritableDatabase().execSQL("DROP TRIGGER IF EXISTS editor_delete_failure"));
        }
    }

    private static SourceEditViewModel editorModel(ActivityScenario<SourceEditActivity> scenario) {
        AtomicReference<SourceEditViewModel> model = new AtomicReference<>();
        scenario.onActivity(activity -> model.set(
                new ViewModelProvider(activity).get(SourceEditViewModel.class)));
        return model.get();
    }

    private static Menu editorMenu(SourceEditActivity activity) {
        Menu menu = new PopupMenu(activity, activity.findViewById(R.id.labelEditText)).getMenu();
        activity.onCreateOptionsMenu(menu);
        activity.onPrepareOptionsMenu(menu);
        return menu;
    }

    private static void dispatchEditorAction(SourceEditActivity activity, int action) {
        assertTrue(activity.onOptionsItemSelected(editorMenu(activity).findItem(action)));
    }

    private static void assertPendingEditor(ActivityScenario<SourceEditActivity> scenario,
                                           SourceEditViewModel model) {
        scenario.onActivity(activity -> {
            assertSame(model, new ViewModelProvider(activity).get(SourceEditViewModel.class));
            assertEquals(SourceEditViewModel.Status.PENDING, model.getStatus().getValue());
            assertFalse(activity.isFinishing());
            int[] controls = {R.id.labelEditText, R.id.location_edit_text, R.id.url_button,
                    R.id.file_button, R.id.block_format_button, R.id.allow_format_button,
                    R.id.redirected_hosts_checkbox, R.id.file_location_text_view};
            for (int id : controls) {
                assertFalse("Pending control must stay disabled: " + id,
                        activity.findViewById(id).isEnabled());
            }
            Menu menu = editorMenu(activity);
            assertFalse(menu.findItem(R.id.apply_action).isEnabled());
            assertFalse(menu.findItem(R.id.delete_action).isEnabled());
            assertFalse(menu.findItem(R.id.auto_update_action).isEnabled());
        });
    }

    private static void assertRetryableEditor(ActivityScenario<SourceEditActivity> scenario,
                                            int error) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity -> {
            assertFalse(activity.isFinishing());
            assertTrue(activity.findViewById(R.id.labelEditText).isEnabled());
            assertTrue(activity.findViewById(R.id.location_edit_text).isEnabled());
            assertTrue(editorMenu(activity).findItem(R.id.apply_action).isEnabled());
            assertTrue(editorMenu(activity).findItem(R.id.delete_action).isEnabled());
            TextView field = activity.findViewById(R.id.location_edit_text);
            assertEquals(activity.getString(error), String.valueOf(field.getError()));
        });
    }

    private void confirmEditorDelete() throws Exception {
        clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_delete));
        clickAccessibilityText(this.context.getString(R.string.source_edit_delete_confirm_action));
    }

    private static void awaitEditorClosed(ActivityScenario<SourceEditActivity> scenario) {
        waitForDiskIoIdle();
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (scenario.getState() == Lifecycle.State.DESTROYED) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("Mutation must close the current editor");
    }

    private static void assertMutationSucceeded(SourceEditViewModel model) {
        waitForDiskIoIdle();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertEquals(SourceEditViewModel.Status.SUCCEEDED, model.getStatus().getValue());
            assertTrue("Success must not reopen the mutation guard", model.isMutationBlocked());
        });
    }

    private static void holdDiskIo(CountDownLatch release) throws InterruptedException {
        CountDownLatch held = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(() -> {
            held.countDown();
            try {
                if (!release.await(60, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out holding source editor load");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            }
        });
        assertTrue(held.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }

    @Test(timeout = 120_000)
    public void busyUpdateRejectsSaveAndDeleteThenDeleteClearsRuntime() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> this.sourceModel.syncHostEntries());
        AppDatabase database = AppDatabase.getInstance(this.context);
        assertNotNull(database.hostEntryDao().getEntry("ads.delete-proof.example"));
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        CountDownLatch gateHeld = new CountDownLatch(1);
        CountDownLatch releaseGate = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> holder = null;
        try (ActivityScenario<SourceEditActivity> ignored = ActivityScenario.launch(intent)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            holder = executor.submit(() -> this.sourceModel.runSourceMutation(() -> {
                gateHeld.countDown();
                try {
                    if (!releaseGate.await(60, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for mutation test");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return null;
            }));
            assertTrue(gateHeld.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));

            saveSource(activity, EDIT_LABEL, EDIT_URL);
            waitForDiskIoIdle();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFieldError(activity, R.id.location_edit_text,
                    this.context.getString(R.string.error_update_in_progress_message));
            assertEquals(DELETE_LABEL, waitForSource(DELETE_URL).getLabel());
            assertFalse(database.hostsSourceDao().getByUrl(EDIT_URL).isPresent());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));

            clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_delete));
            clickAccessibilityText(this.context.getString(R.string.source_edit_delete_confirm_action));
            waitForDiskIoIdle();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFieldError(activity, R.id.location_edit_text,
                    this.context.getString(R.string.error_update_in_progress_message));
            assertEquals(DELETE_SOURCE_ID, waitForSource(DELETE_URL).getId());
            assertNotNull(database.hostEntryDao().getEntry("ads.delete-proof.example"));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    assertFalse(activity.isFinishing()));

            releaseGate.countDown();
            holder.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_delete));
            clickAccessibilityText(this.context.getString(R.string.source_edit_delete_confirm_action));
            waitForSourceMissing(DELETE_URL);
            waitForDiskIoIdle();
            assertNull(database.hostEntryDao().getEntry("ads.delete-proof.example"));
            assertEquals(ListType.ALLOWED,
                    database.hostEntryDao().resolveEntry("ads.delete-proof.example").getType());
            assertSourceRootStageEmpty();
        } finally {
            releaseGate.countDown();
            executor.shutdownNow();
            executor.awaitTermination(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }
    }

    @Test(timeout = 120_000)
    public void urlEditClearsOldRuntimeBeforeReplacementDownloadCompletes() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> this.sourceModel.syncHostEntries());
        AppDatabase database = AppDatabase.getInstance(this.context);
        assertNotNull(database.hostEntryDao().getEntry("ads.delete-proof.example"));
        CountDownLatch requested = new CountDownLatch(1);
        CountDownLatch respond = new CountDownLatch(1);
        Field field = SourceModel.class.getDeclaredField("cachedHttpClient");
        field.setAccessible(true);
        Object originalClient = field.get(this.sourceModel);
        field.set(this.sourceModel, new OkHttpClient.Builder().addInterceptor(chain -> {
            requested.countDown();
            try {
                if (!respond.await(30, TimeUnit.SECONDS)) {
                    throw new java.io.IOException("Timed out waiting for download release");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(e);
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(503).message("Unavailable")
                    .body(ResponseBody.create("", MediaType.get("text/plain"))).build();
        }).build());
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> ignored = ActivityScenario.launch(intent)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            saveSource(activity, EDIT_LABEL, EDIT_URL);
            assertEquals(DELETE_SOURCE_ID, waitForSource(EDIT_URL).getId());
            waitForDiskIoIdle();
            assertTrue(requested.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            assertEquals(0, countListRowsForSource(DELETE_SOURCE_ID));
            assertNull(database.hostEntryDao().getEntry("ads.delete-proof.example"));
            assertEquals(ListType.ALLOWED,
                    database.hostEntryDao().resolveEntry("ads.delete-proof.example").getType());
            assertSourceRootStageEmpty();
        } finally {
            respond.countDown();
            InstrumentedTestState.resetForPassiveRootUi(this.context, "finish URL edit download");
            field.set(this.sourceModel, originalClient);
        }
    }

    private void assertSourceRootStageEmpty() {
        try (Cursor cursor = AppDatabase.getInstance(this.context).getOpenHelper()
                .getReadableDatabase().query(
                        "SELECT COUNT(*) FROM root_host_entries_stage WHERE source_id = ?",
                        new Object[]{DELETE_SOURCE_ID})) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
    }

    @Test(timeout = 120_000)
    public void customSourceAddRejectsInvalidUrlThenEditPersistsMetadata() throws Exception {
        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        navigateToSources(scenario);
        HomeActivity homeActivity = waitForHomeActivity();

        clickViewById(homeActivity, R.id.hosts_sources_add);
        clickAccessibilityText(this.context.getString(R.string.filter_add_custom));

        SourceEditActivity addActivity = waitForActivity(SourceEditActivity.class);
        saveSource(addActivity, ADD_LABEL, INVALID_URL);
        waitForSourceMissing(INVALID_URL);
        assertFieldError(addActivity, R.id.location_edit_text,
                this.context.getString(R.string.source_edit_location_invalid));

        saveSource(addActivity, ADD_LABEL, ADD_URL);
        HostsSource added = waitForSource(ADD_URL);
        assertEquals(ADD_LABEL, added.getLabel());
        assertTrue(added.isEnabled());
        assertFalse(added.isAllowEnabled());
        assertFalse(added.isRedirectEnabled());

        homeActivity = waitForHomeActivity();
        waitForSourceCard(homeActivity, ADD_LABEL);
        clickSourceCard(homeActivity, ADD_LABEL);

        SourceEditActivity editActivity = waitForActivity(SourceEditActivity.class);
        // Resuming the editor can precede its asynchronous source lookup.
        waitForFieldText(editActivity, R.id.labelEditText, ADD_LABEL);
        assertFieldText(editActivity, R.id.labelEditText, ADD_LABEL);
        assertFieldText(editActivity, R.id.location_edit_text, ADD_URL);
        clickViewById(editActivity, R.id.allow_format_button);

        saveSource(editActivity, EDIT_LABEL, EDIT_URL);
        HostsSource edited = waitForSource(EDIT_URL);
        assertEquals(EDIT_LABEL, edited.getLabel());
        assertTrue(edited.isEnabled());
        assertTrue(edited.isAllowEnabled());
        assertFalse(edited.isRedirectEnabled());
        waitForSourceMissing(ADD_URL);
    }

    @Test(timeout = 120_000)
    public void renamingDisabledSourcePreservesIdentityAndDownloadedRules() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            database.hostsSourceDao().applySourceSelection(DELETE_SOURCE_ID, false);
            database.hostsSourceDao().updateEntityTag(DELETE_SOURCE_ID, "saved-etag");
            database.hostsSourceDao().updateSize(DELETE_SOURCE_ID);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> ignored = ActivityScenario.launch(intent)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            saveSource(activity, EDIT_LABEL, DELETE_URL);
            waitForSourceLabel(DELETE_URL, EDIT_LABEL);
            HostsSource renamed = waitForSource(DELETE_URL);
            assertEquals(DELETE_SOURCE_ID, renamed.getId());
            assertFalse(renamed.isEnabled());
            assertEquals("saved-etag", renamed.getEntityTag());
            assertEquals(1, renamed.getSize());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
        }
    }

    @Test(timeout = 120_000)
    public void duplicateUrlEditLeavesBothSourcesAndRulesIntact() throws Exception {
        seedDownloadedSource(this.context);
        runDatabaseWork(this.context, database -> {
            HostsSource other = new HostsSource();
            other.setLabel(ADD_LABEL);
            other.setUrl(ADD_URL);
            database.hostsSourceDao().insert(other);
        });
        Intent intent = new Intent(this.context, SourceEditActivity.class)
                .putExtra(SourceEditActivity.SOURCE_ID, DELETE_SOURCE_ID);
        try (ActivityScenario<SourceEditActivity> ignored = ActivityScenario.launch(intent)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            waitForFieldText(activity, R.id.labelEditText, DELETE_LABEL);
            saveSource(activity, EDIT_LABEL, ADD_URL);
            waitForDiskIoIdle();
            assertEquals(DELETE_SOURCE_ID, waitForSource(DELETE_URL).getId());
            assertEquals(ADD_LABEL, waitForSource(ADD_URL).getLabel());
            assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                TextInputEditText field = activity.findViewById(R.id.location_edit_text);
                assertNotNull("Duplicate URL must be explained in the editor", field.getError());
                assertFalse(activity.isFinishing());
            });
        }
    }

    @Test(timeout = 120_000)
    public void pastedUrlCanBeSavedWithoutChoosingALabel() throws Exception {
        try (ActivityScenario<SourceEditActivity> ignored =
                     ActivityScenario.launch(SourceEditActivity.class)) {
            SourceEditActivity activity = waitForActivity(SourceEditActivity.class);
            assertFieldText(activity, R.id.location_edit_text, "");
            saveSource(activity, "", "  " + ADD_URL + "\n");
            HostsSource source = waitForSource(ADD_URL);
            assertEquals("example.com", source.getLabel());
            assertTrue(source.isEnabled());
            long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
            while (SystemClock.uptimeMillis() < deadline && AppDatabase.getInstance(this.context)
                    .hostEntryDao().getEntry("ads.url-import.example") == null) {
                SystemClock.sleep(50);
            }
            assertNotNull("Saving a new URL must download and publish its rules",
                    AppDatabase.getInstance(this.context).hostEntryDao()
                            .getEntry("ads.url-import.example"));
        }
    }

    @Test(timeout = 120_000)
    public void deleteSourceRequiresConfirmationAndRemovesDownloadedRules() throws Exception {
        seedDownloadedSource(this.context);

        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        navigateToSources(scenario);
        HomeActivity homeActivity = waitForHomeActivity();
        waitForSourceCard(homeActivity, DELETE_LABEL);
        clickSourceCard(homeActivity, DELETE_LABEL);

        SourceEditActivity editActivity = waitForActivity(SourceEditActivity.class);
        assertFieldText(editActivity, R.id.labelEditText, DELETE_LABEL);
        assertFieldText(editActivity, R.id.location_edit_text, DELETE_URL);
        assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));

        clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_delete));
        assertAccessibilityText(this.context.getString(R.string.source_edit_delete_confirm_title));
        assertAccessibilityText(this.context.getString(
                R.string.source_edit_delete_confirm_message, DELETE_LABEL));
        clickAccessibilityText(this.context.getString(R.string.button_cancel));
        waitForSource(DELETE_URL);
        assertEquals(1, countListRowsForSource(DELETE_SOURCE_ID));

        clickAccessibilityText(this.context.getString(R.string.checkbox_list_context_delete));
        clickAccessibilityText(this.context.getString(
                R.string.source_edit_delete_confirm_action));

        waitForSourceMissing(DELETE_URL);
        waitForListRowsMissing(DELETE_SOURCE_ID);
        homeActivity = waitForHomeActivity();
        waitForSourceCardMissing(homeActivity, DELETE_LABEL);
    }

    private static void navigateToSources(ActivityScenario<HomeActivity> scenario) {
        scenario.onActivity(activity -> activity.navigateTo(R.id.nav_sources));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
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

    private static void saveSource(
            SourceEditActivity activity,
            String label,
            String url) throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            TextInputEditText labelField = activity.findViewById(R.id.labelEditText);
            TextInputEditText locationField = activity.findViewById(R.id.location_edit_text);
            assertNotNull(labelField);
            assertNotNull(locationField);
            labelField.setText(label);
            locationField.setText(url);
        });
        clickAccessibilityText(ApplicationProvider.getApplicationContext()
                .getString(R.string.checkbox_list_context_apply));
    }

    private static void assertFieldText(Activity activity, int viewId, String expectedText) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            TextView field = activity.findViewById(viewId);
            assertNotNull(field);
            assertEquals(expectedText, field.getText().toString());
        });
    }

    private static void waitForFieldText(Activity activity, int viewId, String text) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<String> value = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    value.set(((TextView) activity.findViewById(viewId)).getText().toString()));
            if (text.equals(value.get())) {
                return;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Editor did not load " + text);
    }

    private static void waitForSourceLabel(String url, String label) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (label.equals(waitForSource(url).getLabel())) {
                return;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Source label was not saved");
    }

    private static void assertFieldError(Activity activity, int viewId, String expectedError) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            TextInputEditText field = activity.findViewById(viewId);
            assertNotNull(field);
            assertEquals(expectedError, String.valueOf(field.getError()));
        });
    }

    private static void clickViewById(Activity activity, int viewId) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<View> viewRef = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                View view = findViewById(activity.getWindow().getDecorView(), viewId);
                if (view != null && view.isShown()) {
                    viewRef.set(view);
                }
            });
            View view = viewRef.get();
            if (view != null) {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(view::performClick);
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting to click view " + viewId);
    }

    private static void waitForSourceCard(Activity activity, String label) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<MaterialCardView> cardRef = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    cardRef.set(findSourceCardByLabel(
                            activity.getWindow().getDecorView(), label)));
            if (cardRef.get() != null) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for source card: " + label);
    }

    private static void waitForSourceCardMissing(Activity activity, String label) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<MaterialCardView> cardRef = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    cardRef.set(findSourceCardByLabel(
                            activity.getWindow().getDecorView(), label)));
            if (cardRef.get() == null) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Source card remained visible: " + label);
    }

    private static void clickSourceCard(Activity activity, String label) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            MaterialCardView card = findSourceCardByLabel(
                    activity.getWindow().getDecorView(), label);
            assertNotNull("Expected source card for " + label, card);
            assertTrue("Expected source card click to be handled.", card.performClick());
        });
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

    private static void assertAccessibilityText(String expectedText) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .getRootInActiveWindow();
            try {
                AccessibilityNodeInfo node = root == null ? null : findText(root, expectedText);
                if (node != null) {
                    node.recycle();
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

    private static boolean nodeTextMatches(AccessibilityNodeInfo node, String expectedText) {
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        return (text != null && expectedText.contentEquals(text))
                || (description != null && expectedText.contentEquals(description));
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain(node);
        try {
            while (current != null) {
                if (current.isClickable()
                        && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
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

    private static View findViewById(View view, int viewId) {
        if (view.getId() == viewId) {
            return view;
        }
        if (!(view instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View match = findViewById(group.getChildAt(i), viewId);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static MaterialCardView findSourceCardByLabel(View view, String label) {
        if (view instanceof TextView
                && view.getId() == R.id.sourceLabel
                && view.isShown()
                && label.contentEquals(((TextView) view).getText())) {
            ViewParent parent = view.getParent();
            while (parent instanceof View) {
                View parentView = (View) parent;
                if (parentView.getId() == R.id.sourceCard
                        && parentView instanceof MaterialCardView) {
                    return (MaterialCardView) parentView;
                }
                parent = parentView.getParent();
            }
        }
        if (!(view instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            MaterialCardView match = findSourceCardByLabel(group.getChildAt(i), label);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static SourceEditActivity waitForActivity(
            Class<SourceEditActivity> activityClass) throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<Activity> resumed = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (activityClass.isInstance(activity)) {
                        resumed.set(activity);
                        return;
                    }
                }
            });
            Activity activity = resumed.get();
            if (activityClass.isInstance(activity)) {
                return activityClass.cast(activity);
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for " + activityClass.getSimpleName());
    }

    private static HostsSource waitForSource(String url) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            Optional<HostsSource> source = AppDatabase.getInstance(
                    ApplicationProvider.getApplicationContext())
                    .hostsSourceDao()
                    .getByUrl(url);
            if (source.isPresent()) {
                return source.get();
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for source: " + url);
    }

    private static void waitForSourceMissing(String url) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            Optional<HostsSource> source = AppDatabase.getInstance(
                    ApplicationProvider.getApplicationContext())
                    .hostsSourceDao()
                    .getByUrl(url);
            if (source.isEmpty()) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Source remained present: " + url);
    }

    private static void waitForListRowsMissing(int sourceId) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (countListRowsForSource(sourceId) == 0) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Downloaded rules remained for source: " + sourceId);
    }

    private static int countListRowsForSource(int sourceId) {
        try (Cursor cursor = AppDatabase.getInstance(ApplicationProvider.getApplicationContext())
                .getOpenHelper()
                .getReadableDatabase()
                .query("SELECT COUNT(*) FROM hosts_lists WHERE source_id = ?",
                        new Object[]{sourceId})) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }

    private static void seedDownloadedSource(Context context) {
        seedDownloadedSource(context, DELETE_URL);
    }

    private static void seedDownloadedSource(Context context, String url) {
        runDatabaseWork(context, database -> {
            HostsSource source = new HostsSource();
            source.setId(DELETE_SOURCE_ID);
            source.setLabel(DELETE_LABEL);
            source.setUrl(url);
            source.setEnabled(true);
            database.hostsSourceDao().insert(source);

            HostListItem item = new HostListItem();
            item.setHost("ads.delete-proof.example");
            item.setType(ListType.BLOCKED);
            item.setKind(RuleKind.EXACT);
            item.setEnabled(true);
            item.setSourceId(DELETE_SOURCE_ID);
            item.setGeneration(0);
            database.hostsListItemDao().insert(item);
        });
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
    }

    private interface DatabaseWork {
        void run(AppDatabase database);
    }

    private static final class InertAdBlockModel extends AdBlockModel {
        InertAdBlockModel(Context context) {
            super(context);
        }

        @Override
        public AdBlockMethod getMethod() {
            return AdBlockMethod.ROOT;
        }

        @Override
        public void apply() {
            this.applied.postValue(true);
        }

        @Override
        public void revert() {
            this.applied.postValue(false);
        }

        @Override
        public boolean isRecordingLogs() {
            return false;
        }

        @Override
        public void setRecordingLogs(boolean recording) {
        }

        @Override
        public List<String> getLogs() {
            return Collections.emptyList();
        }

        @Override
        public void clearLogs() {
        }
    }
}
