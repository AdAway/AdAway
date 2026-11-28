package org.adaway.ui.hosts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.DatabaseUtils;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.work.WorkManager;

import com.google.android.material.button.MaterialButton;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.VisibleTextAction;
import org.adaway.ui.source.SourceEditActivity;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** WF:LEG-002 / B9-EDIT-001: real DocumentsUI results, editor recreation and durable read grants. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class StandaloneSourcesPickerRecreationInstrumentedTest {
    private static final String DRAFT = "Unsaved picker draft";
    private static final String STORAGE = "com.android.externalstorage.documents";
    private static final String FAIL_INSERT_TRIGGER = "fail_picker_fixture_insert";
    private final Context context = ApplicationProvider.getApplicationContext();
    private final Instrumentation inst = InstrumentationRegistry.getInstrumentation();
    private ActivityManager.AppTask task;
    private File fixture;
    private SourceOperationCoordinator.Lease saveRefreshSlot;

    private enum Journey { CANCEL, DISCARD, SAVE }

    public static class OwnerProbe extends ViewModel {}

    @Before public void prepare() {
        InstrumentedTestState.resetForPassiveRootUi(context, "prepare standalone picker");
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
    }

    @After public void cleanUp() throws Exception {
        // A cancelled worker can still be unwinding. Keep it out of the importer through cleanup.
        try (var slot = saveRefreshSlot) {
            try {
                if (task != null) task.finishAndRemoveTask();
                if (slot != null) {
                    inst.waitForIdleSync();
                    sourceRows(); // Drain any editor Save before cancelling its queued refresh.
                }
            } finally {
                try {
                    InstrumentedTestState.resetForPassiveRootUi(context, "finish standalone picker");
                } finally {
                    removeFixture();
                }
            }
        }
    }

    private void removeFixture() throws Exception {
        if (fixture == null) return;
        Uri uri = document(fixture);
        var dao = AppDatabase.getInstance(context).hostsSourceDao();
        dao.getByUrl(uri.toString()).ifPresent(dao::delete);
        if (hasReadGrant(uri)) context.getContentResolver().releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Files.deleteIfExists(fixture.toPath());
        assertTrue("Fixture source survived cleanup", dao.getByUrl(uri.toString()).isEmpty());
        assertFalse("Fixture read grant survived cleanup", hasReadGrant(uri));
        assertTrue("Fixture file survived cleanup", Files.notExists(fixture.toPath()));
    }

    @Test(timeout = 90_000)
    public void cancelFilePickerAfterRecreationReturnsToUnsavedEditor() throws Exception {
        exercisePicker(Journey.CANCEL);
    }

    @Test(timeout = 90_000)
    public void pickTinyFileAfterRecreationDeliversUriToUnsavedEditor() throws Exception {
        exercisePicker(Journey.DISCARD);
    }

    @Test(timeout = 120_000)
    public void failedFileSaveRollsBackGrantThenRetrySurvivesDiscardAndReopen() throws Exception {
        // Exercise the real enqueue, but keep its worker from importing unrelated subscriptions.
        var operations = ((AdAwayApplication) context.getApplicationContext()).getSourceOperations();
        saveRefreshSlot = operations.tryAcquire();
        assertNotNull("Expected the refresh worker's update slot to be idle", saveRefreshSlot);
        exercisePicker(Journey.SAVE);
        assertEquals("Successful Save must enqueue one source refresh", 1,
                WorkManager.getInstance(context).getWorkInfosForUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                        .get(5, TimeUnit.SECONDS).size());
    }

    private void exercisePicker(Journey journey) throws Exception {
        if (journey != Journey.CANCEL) {
            // Android/media (unlike Android/data) is browsable by DocumentsUI.
            File directory = context.getExternalMediaDirs()[0];
            assertNotNull("Primary shared storage is required", directory);
            fixture = File.createTempFile("adaway-picker-", ".txt", directory);
            Files.write(fixture.toPath(), "0.0.0.0 picker.example\n".getBytes(StandardCharsets.UTF_8));
        }
        Uri uri = fixture == null ? null : document(fixture);
        boolean grantedBeforePick = uri != null && hasReadGrant(uri);
        Uri startFolder = fixture == null ? DocumentsContract.buildRootUri(STORAGE, "primary")
                : document(fixture.getParentFile());
        List<Intent> launches = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) {
                    launches.add(new Intent(intent));
                    // Only a starting folder hint. DocsUI itself must supply the result and grant.
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, startFolder);
                } else if (intent.getComponent() != null && SourceEditActivity.class.getName()
                        .equals(intent.getComponent().getClassName())) {
                    launches.add(new Intent(intent));
                }
                return null;
            }
        };
        inst.addMonitor(monitor);
        try {
            context.startActivity(new Intent(context, HostsSourcesActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
            HostsSourcesActivity sources = resumed(HostsSourcesActivity.class);
            int taskId = sources.getTaskId();
            task = context.getSystemService(ActivityManager.class).getAppTasks().stream()
                    .filter(t -> t.getTaskInfo().taskId == taskId).findFirst()
                    .orElseThrow(() -> new AssertionError("Missing standalone task"));
            Map<Integer, String> rows = sourceRows();
            assertNoRefresh();
            OwnerProbe owner = onMain(() -> {
                OwnerProbe probe = sourcesOwner(sources);
                assertTrue(sources.findViewById(R.id.hosts_sources_add).performClick());
                return probe;
            });
            VisibleTextAction.click(context.getString(R.string.filter_add_custom));
            SourceEditActivity editor = resumed(SourceEditActivity.class);
            int[] tap = onMain(() -> {
                assertEquals(taskId, editor.getTaskId());
                ((TextView) editor.findViewById(R.id.labelEditText)).setText(DRAFT);
                MaterialButton file = editor.findViewById(R.id.file_button);
                Rect visible = new Rect();
                assertTrue("File toggle must be enabled and visible",
                        file.isEnabled() && file.isShown() && file.getLocalVisibleRect(visible));
                int[] point = new int[2];
                file.getLocationOnScreen(point);
                point[0] += visible.centerX();
                point[1] += visible.centerY();
                return point;
            });
            // Checking File launches the picker. Tapping the file row too would launch it twice.
            long down = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        tap[0], tap[1], 0);
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try {
                    inst.sendPointerSync(event);
                } finally {
                    event.recycle();
                }
            }
            awaitFilePicker(editor, launches);

            // ActivityScenario.recreate() would first bring Sources to the front, displacing
            // the pending picker. Recreate both covered activities in place instead.
            inst.runOnMainSync(sources::recreate);
            inst.runOnMainSync(editor::recreate);
            await("both old activity instances destroyed", () -> onMain(() ->
                    sources.isDestroyed() && editor.isDestroyed()));
            assertTrue("The picker must still own focus", activePackage().endsWith(".documentsui"));
            if (fixture == null) {
                assertTrue(inst.getUiAutomation().performGlobalAction(
                        AccessibilityService.GLOBAL_ACTION_BACK));
            } else {
                clickFixture();
            }

            SourceEditActivity restored = resumed(SourceEditActivity.class);
            assertNotSame(editor, restored);
            onMain(() -> {
                assertEquals(taskId, restored.getTaskId());
                TextView label = restored.findViewById(R.id.labelEditText);
                assertEquals(DRAFT, label.getText().toString());
                assertTrue(((MaterialButton) restored.findViewById(R.id.file_button)).isChecked());
                TextView location = restored.findViewById(R.id.file_location_text_view);
                assertTrue(location.isShown());
                assertNull(location.getError());
                assertEquals(fixture == null ? context.getString(R.string.source_edit_file_hint)
                        : document(fixture).toString(), location.getText().toString());
                return null;
            });
            boolean grantedAfterPick = uri != null && hasReadGrant(uri);
            if (uri != null) {
                SourceEditActivity rotated = rotateEditor(restored);
                assertFileDraft(rotated, DRAFT, uri);
                assertEquals("Rotation changed the selected document's persisted read grant",
                        grantedAfterPick, hasReadGrant(uri));
                assertEquals("Rotation must not save the draft", rows, sourceRows());
                if (journey == Journey.SAVE) {
                    failInsertThenRetry(rotated, uri, rows, grantedBeforePick, grantedAfterPick);
                }
            }
            if (journey != Journey.SAVE) {
                inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            }
            HostsSourcesActivity returned = resumed(HostsSourcesActivity.class);
            assertNotSame(sources, returned);
            onMain(() -> {
                assertEquals(taskId, returned.getTaskId());
                assertSame(owner, sourcesOwner(returned));
                assertTrue(returned.findViewById(R.id.hosts_sources_add).isShown());
                assertEquals("Exactly one custom editor and one picker launch", 2, launches.size());
                assertEquals(SourceEditActivity.class.getName(),
                        launches.get(0).getComponent().getClassName());
                Intent pick = launches.get(1);
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, pick.getAction());
                assertTrue(pick.hasCategory(Intent.CATEGORY_OPENABLE));
                assertEquals("*/*", pick.getType());
                return null;
            });
            assertEquals("Only standalone Sources remains", 1, task.getTaskInfo().numActivities);
            if (journey == Journey.SAVE) {
                assertSavedGrantSurvivesAnotherDraft(returned, uri, rows);
            } else {
                assertEquals("An unsaved file draft must not change subscriptions", rows, sourceRows());
                if (uri != null) {
                    assertEquals("Back must restore the pre-pick read grant (after pick: "
                            + grantedAfterPick + ")", grantedBeforePick, hasReadGrant(uri));
                }
                assertNoRefresh();
            }
        } finally {
            inst.removeMonitor(monitor);
        }
    }

    private SourceEditActivity rotateEditor(SourceEditActivity editor) {
        int orientation = onMain(() -> {
            boolean portrait = editor.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_PORTRAIT;
            editor.setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            return portrait ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        });
        await("selected editor destroyed by rotation", () -> onMain(editor::isDestroyed));
        SourceEditActivity rotated = resumed(SourceEditActivity.class);
        assertEquals(orientation, rotated.getResources().getConfiguration().orientation);
        return rotated;
    }

    private void assertFileDraft(SourceEditActivity editor, String label, Uri uri) {
        await("file editor showing " + uri, () -> onMain(() -> {
            TextView location = editor.findViewById(R.id.file_location_text_view);
            TextView name = editor.findViewById(R.id.labelEditText);
            return location.isShown() && uri.toString().contentEquals(location.getText())
                    && label.contentEquals(name.getText())
                    && ((MaterialButton) editor.findViewById(R.id.file_button)).isChecked();
        }));
    }

    private void failInsertThenRetry(SourceEditActivity editor, Uri uri, Map<Integer, String> rows,
                                     boolean grantedBeforePick, boolean grantedAfterPick) throws Exception {
        var db = AppDatabase.getInstance(context).getOpenHelper().getWritableDatabase();
        db.execSQL("CREATE TRIGGER " + FAIL_INSERT_TRIGGER + " BEFORE INSERT ON hosts_sources "
                + "WHEN NEW.url = " + DatabaseUtils.sqlEscapeString(uri.toString())
                + " BEGIN SELECT RAISE(ABORT, 'failed picker fixture insert'); END");
        try {
            clickSave();
            String error = context.getString(R.string.source_edit_save_failed);
            await("Save reports the failed write on the file field", () -> onMain(() -> {
                TextView field = editor.findViewById(R.id.file_location_text_view);
                return error.equals(String.valueOf(field.getError()));
            }));
            assertFileDraft(editor, DRAFT, uri);
            assertEquals("Failed Save changed subscriptions", rows, sourceRows());
            assertEquals("Failed Save left a durable grant (after pick: " + grantedAfterPick + ")",
                    grantedBeforePick, hasReadGrant(uri));
            assertNoRefresh();
        } finally {
            db.execSQL("DROP TRIGGER IF EXISTS " + FAIL_INSERT_TRIGGER);
            try (var triggers = db.query("SELECT name FROM sqlite_master WHERE type='trigger' AND name=?",
                    new Object[]{FAIL_INSERT_TRIGGER})) {
                assertEquals("Fixture insert trigger survived cleanup", 0, triggers.getCount());
            }
        }
        clickSave();
    }

    private void assertSavedGrantSurvivesAnotherDraft(HostsSourcesActivity sources, Uri uri,
                                                      Map<Integer, String> before) throws Exception {
        var dao = AppDatabase.getInstance(context).hostsSourceDao();
        HostsSource saved = dao.getByUrl(uri.toString()).orElseThrow(() ->
                new AssertionError("Retry closed the editor without saving the file source"));
        Map<Integer, String> savedRows = sourceRows();
        assertEquals(before.size() + 1, savedRows.size());
        assertTrue(savedRows.entrySet().containsAll(before.entrySet()));
        assertEquals(DRAFT, saved.getLabel());
        assertTrue("Successful Save did not retain the read grant", hasReadGrant(uri));

        assertTrue(onMain(() -> sources.findViewById(R.id.hosts_sources_add).performClick()));
        VisibleTextAction.click(context.getString(R.string.filter_add_custom));
        SourceEditActivity second = resumed(SourceEditActivity.class);
        String abandoned = "Another unsaved file draft";
        inst.runOnMainSync(() -> ((TextView) second.findViewById(R.id.labelEditText))
                .setText(abandoned));
        VisibleTextAction.click(context.getString(R.string.source_edit_file));
        clickFixture();
        assertFileDraft(resumed(SourceEditActivity.class), abandoned, uri);
        inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        HostsSourcesActivity returned = resumed(HostsSourcesActivity.class);
        assertEquals("Discarding the second draft changed the saved rows", savedRows, sourceRows());
        assertTrue("Discard revoked the saved source's grant", hasReadGrant(uri));

        await("accessible saved source row", () -> {
            if (clickLabel(context.getPackageName(), saved.getLabel())) return true;
            inst.runOnMainSync(() -> {
                RecyclerView list = returned.findViewById(R.id.hosts_sources_list);
                list.scrollBy(0, list.getHeight() / 2);
            });
            return false;
        });
        SourceEditActivity reopened = resumed(SourceEditActivity.class);
        assertEquals(saved.getId(), reopened.getIntent().getIntExtra(SourceEditActivity.SOURCE_ID, -1));
        assertFileDraft(reopened, DRAFT, uri);
        assertEquals(savedRows, sourceRows());
        assertTrue("Reopened file source lost the persisted read grant", hasReadGrant(uri));
    }

    private static OwnerProbe sourcesOwner(HostsSourcesActivity activity) {
        var fm = activity.getSupportFragmentManager();
        fm.executePendingTransactions();
        assertEquals("Standalone Sources must have just one fragment", 1, fm.getFragments().size());
        Fragment child = fm.findFragmentById(android.R.id.content);
        assertTrue(child instanceof HostsSourcesFragment && child.isResumed());
        return new ViewModelProvider(child).get(OwnerProbe.class);
    }

    private Map<Integer, String> sourceRows() throws Exception {
        AppDatabase db = AppDatabase.getInstance(context);
        db.getOpenHelper().getReadableDatabase();
        // Queue behind first-open seeding and any writes submitted by the UI.
        return CompletableFuture.supplyAsync(() -> db.hostsSourceDao().getAll().stream()
                .collect(Collectors.toMap(HostsSource::getId, HostsSource::getUrl)),
                AppExecutors.getInstance().diskIO()).get(10, TimeUnit.SECONDS);
    }

    private void assertNoRefresh() throws Exception {
        WorkManager work = WorkManager.getInstance(context);
        assertTrue("Picker navigation must not enqueue even a completed refresh",
                work.getWorkInfosForUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                        .get(5, TimeUnit.SECONDS).isEmpty());
        assertTrue("No extra unnamed immediate refresh", work.getWorkInfosByTag(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class.getName())
                .get(5, TimeUnit.SECONDS).isEmpty());
    }

    private static Uri document(File file) {
        String relative = Environment.getExternalStorageDirectory().toPath()
                .relativize(file.toPath()).toString();
        return DocumentsContract.buildDocumentUri(STORAGE, "primary:" + relative);
    }

    private boolean hasReadGrant(Uri uri) {
        return context.getContentResolver().getPersistedUriPermissions().stream()
                .anyMatch(p -> p.isReadPermission() && uri.equals(p.getUri()));
    }

    private String activePackage() {
        AccessibilityNodeInfo root = inst.getUiAutomation().getRootInActiveWindow();
        if (root == null) return "<no active window>";
        try {
            return String.valueOf(root.getPackageName());
        } finally {
            root.recycle();
        }
    }

    private void awaitFilePicker(SourceEditActivity editor, List<Intent> launches) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        String foreground;
        do {
            foreground = activePackage();
            if (foreground.endsWith(".documentsui")) break;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        String window = foreground;
        onMain(() -> {
            boolean checked = ((MaterialButton) editor.findViewById(R.id.file_button)).isChecked();
            long picks = launches.stream()
                    .filter(i -> Intent.ACTION_OPEN_DOCUMENT.equals(i.getAction())).count();
            assertTrue("After one File tap: fileChecked=" + checked + ", OPEN_DOCUMENT launches="
                    + picks + ", foreground=" + window + ", observed intents=" + launches,
                    checked && picks == 1 && window.endsWith(".documentsui"));
            return null;
        });
    }

    private void clickSave() {
        String save = context.getString(R.string.checkbox_list_context_apply);
        await("clickable Save action", () -> clickLabel(context.getPackageName(), save));
    }

    private void clickFixture() {
        await("clickable fixture in DocumentsUI", () -> clickLabel(".documentsui", fixture.getName()));
    }

    private boolean clickLabel(String packageSuffix, String label) {
        AccessibilityNodeInfo root = inst.getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            if (!String.valueOf(root.getPackageName()).endsWith(packageSuffix)) return false;
            List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByText(label);
            try {
                for (AccessibilityNodeInfo match : matches) {
                    if (!match.isVisibleToUser() || !(label.equals(String.valueOf(match.getText()))
                            || label.equals(String.valueOf(match.getContentDescription())))) {
                        continue;
                    }
                    // DocsUI's item delegate can expose ACTION_CLICK without isClickable().
                    AccessibilityNodeInfo row = AccessibilityNodeInfo.obtain(match);
                    try {
                        while (row != null) {
                            if (row.getActionList().contains(
                                    AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                                    && row.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                            AccessibilityNodeInfo parent = row.getParent();
                            row.recycle();
                            row = parent;
                        }
                    } finally {
                        if (row != null) row.recycle();
                    }
                }
                return false;
            } finally {
                for (AccessibilityNodeInfo match : matches) match.recycle();
            }
        } finally {
            root.recycle();
        }
    }

    private <T extends Activity> T resumed(Class<T> type) {
        AtomicReference<T> found = new AtomicReference<>();
        await(type.getSimpleName() + " resumed with focus", () -> onMain(() -> {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).stream()
                    .filter(type::isInstance).filter(Activity::hasWindowFocus).map(type::cast)
                    .findFirst().ifPresent(found::set);
            return found.get() != null;
        }));
        return found.get();
    }

    private <T> T onMain(Callable<T> check) {
        FutureTask<T> result = new FutureTask<>(check);
        inst.runOnMainSync(result);
        try {
            return result.get();
        } catch (Exception e) {
            throw new AssertionError("Main-thread check failed", e);
        }
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Timed out waiting for " + description);
    }
}
