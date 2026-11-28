package org.adaway.ui.hosts;

import static org.adaway.ui.hosts.ScheduleRegressionTestSupport.clickPickerRow;
import static org.adaway.ui.hosts.ScheduleRegressionTestSupport.drainDiskAndMain;
import static org.adaway.ui.hosts.ScheduleRegressionTestSupport.waitFor;
import static org.adaway.ui.hosts.ScheduleRegressionTestSupport.withDialogView;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.EditText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.android.material.appbar.MaterialToolbar;

import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.home.HomeActivity;
import org.adaway.util.Constants;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 30)
public class FilterSetDismissalInstrumentedTest {
    private enum Exit { CANCEL, BACK, OUTSIDE, ROTATE }
    private static final String ACTIVE = "Weekly dismissal fixture";
    private static final String URL = "https://dismissal.test/list.txt";
    private static final String DRAFT = String.join(" ", Collections.nCopies(8, "Uncommitted profile name"));
    private final Instrumentation input = InstrumentationRegistry.getInstrumentation();
    private final Context context = ApplicationProvider.getApplicationContext();
    private final Map<String, Object> profileBefore = new HashMap<>();
    private final Set<Integer> temporarilyDisabled = new HashSet<>();
    private SharedPreferences prefs;
    private HostsSourceDao dao;
    private Map<String, Boolean> sourcesBefore;
    private WorkManager work;
    private UUID scheduled, pending;

    @Before
    public void setUp() throws Exception {
        InstrumentedTestState.resetForPassiveRootUi(context, "before profile dismissal");
        org.adaway.helper.PreferenceHelper.setAbBlockMethod(context,
                org.adaway.model.adblocking.AdBlockMethod.VPN);
        prefs = context.getSharedPreferences(Constants.PREFS_FILTER_SETS, Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        FilterSetStore.setGlobalSchedule(context, FilterSetStore.SCHEDULE_OFF, 1, 3, 0);
        AppDatabase db = AppDatabase.getInstance(context);
        db.getOpenHelper().getWritableDatabase();
        drainDiskAndMain();
        dao = db.hostsSourceDao();
        HostsSource source = new HostsSource();
        source.setId(93222);
        source.setLabel(ACTIVE);
        source.setUrl(URL);
        source.setEnabled(true);
        dao.insert(source);
        assertTrue(dao.getByUrl(URL).orElseThrow(AssertionError::new).isEnabled());
        work = WorkManager.getInstance(context);
    }

    @After
    public void tearDown() throws Exception {
        drainDiskAndMain();
        if (dao != null) {
            temporarilyDisabled.forEach(id -> dao.setSourceEnabled(id, true));
            dao.getByUrl(URL).ifPresent(dao::delete);
        }
        if (prefs != null) assertTrue(prefs.edit().clear().commit());
        InstrumentedTestState.resetForPassiveRootUi(context, "after profile dismissal");
    }

    @Test(timeout = 120_000)
    public void dismissSaveNameDraftWithEmptySelection() throws Exception {
        for (HostsSource source : dao.getEnabled()) {
            temporarilyDisabled.add(source.getId());
            dao.setSourceEnabled(source.getId(), false);
        }
        assertTrue(dao.getEnabled().isEmpty());
        seedActiveProfile();
        try (ActivityScenario<HomeActivity> screen = ActivityScenario.launch(HomeActivity.class)) {
            screen.onActivity(a -> a.navigateTo(R.id.nav_sources));
            for (Exit exit : Exit.values()) {
                open(screen, R.id.action_hosts_save_filter_set);
                EditText[] field = new EditText[1];
                withDialogView(screen, EditText.class, context.getString(R.string.menu_save_filter_set), edit -> {
                    field[0] = edit;
                    assertEquals("Reopened draft", "", edit.getText().toString());
                    edit.setText(exit == Exit.CANCEL ? ACTIVE : DRAFT);
                    if (exit == Exit.CANCEL) {
                        assertTrue(edit.getRootView().findViewById(android.R.id.button1).performClick());
                    }
                });
                EditText edit = field[0];
                if (exit == Exit.CANCEL) {
                    withDialogView(screen, EditText.class, context.getString(R.string.filter_set_name_duplicate),
                            invalid -> assertEquals(ACTIVE, invalid.getText().toString()));
                } else if (exit == Exit.BACK) {
                    await(screen, "editable dialog is focused", a -> edit.hasWindowFocus() && edit.isLaidOut());
                    int[] point = new int[2];
                    screen.onActivity(a -> {
                        edit.getLocationOnScreen(point);
                        point[0] += edit.getWidth() / 2;
                        point[1] += edit.getHeight() / 2;
                    });
                    tap(point);
                    await(screen, "keyboard shown", a -> edit.hasWindowFocus()
                            && edit.getRootWindowInsets().isVisible(WindowInsets.Type.ime()));
                    input.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    await(screen, "first Back only hides keyboard", a -> edit.hasWindowFocus()
                            && !edit.getRootWindowInsets().isVisible(WindowInsets.Type.ime())
                            && DRAFT.contentEquals(edit.getText()));
                }
                dismiss(screen, edit, exit);
            }
            open(screen, R.id.action_hosts_save_filter_set);
            withDialogView(screen, EditText.class, context.getString(R.string.menu_save_filter_set), edit -> {
                assertEquals("Rotated draft is discarded", "", edit.getText().toString());
                assertTrue(edit.getRootView().findViewById(android.R.id.button2).performClick());
            });
        }
    }

    @Test(timeout = 120_000)
    public void dismissDeleteOfActiveScheduledSetWithPendingSourceUpdate() throws Exception {
        seedActiveProfile();
        OneTimeWorkRequest update = new OneTimeWorkRequest.Builder(SourceUpdateService.HostsSourcesImmediateUpdateWorker.class)
                .setInitialDelay(1, TimeUnit.DAYS).build();
        work.enqueueUniqueWork(SourceUpdateService.WORK_NAME_NOW, ExistingWorkPolicy.KEEP, update)
                .getResult().get(5, TimeUnit.SECONDS);
        pending = update.getId();
        try (ActivityScenario<HomeActivity> screen = ActivityScenario.launch(HomeActivity.class)) {
            screen.onActivity(a -> a.navigateTo(R.id.nav_sources));
            for (Exit exit : Exit.values()) {
                open(screen, R.id.action_hosts_manage_filter_sets);
                clickPickerRow(screen, ACTIVE);
                clickPickerRow(screen, context.getString(R.string.filter_set_delete));
                View[] dialog = new View[1];
                withDialogView(screen, View.class, context.getString(R.string.filter_set_delete_message, ACTIVE),
                        view -> dialog[0] = view.getRootView());
                dismiss(screen, dialog[0], exit);
            }
        }
    }

    private void seedActiveProfile() throws Exception {
        sourcesBefore = sourceFlags();
        Set<String> enabled = dao.getEnabled().stream().map(HostsSource::getUrl).collect(Collectors.toSet());
        FilterSetStore.saveScheduledSet(context, ACTIVE, enabled, FilterSetStore.SCHEDULE_WEEKLY, 4, 7, 25);
        FilterSetStore.setLastRun(context, ACTIVE, 12345L);
        FilterSetStore.setActiveProfile(context, ACTIVE);
        String id = FilterSetStore.getSetIdForDisplayName(context, ACTIVE);
        assertNotNull(id);
        assertEquals(id, prefs.getString("active_profile_id", null));
        prefs.getAll().forEach((key, value) ->
                profileBefore.put(key, value instanceof Set<?> set ? new HashSet<>(set) : value));
        PeriodicWorkRequest timer = new PeriodicWorkRequest.Builder(FilterSetUpdateWorker.class, 1, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.DAYS).build();
        work.enqueueUniquePeriodicWork(FilterSetUpdateService.WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, timer)
                .getResult().get(5, TimeUnit.SECONDS);
        scheduled = timer.getId();
    }

    private Map<String, Boolean> sourceFlags() {
        return dao.getAll().stream().collect(Collectors.toMap(HostsSource::getUrl, HostsSource::isEnabled));
    }

    private void open(ActivityScenario<HomeActivity> screen, int action) {
        await(screen, "Sources toolbar ready", a -> {
            MaterialToolbar bar = a.findViewById(R.id.hosts_sources_toolbar);
            return bar != null && bar.hasWindowFocus() && bar.isShown()
                    && a.findViewById(R.id.hosts_sources_add) != null && bar.getMenu().findItem(action) != null;
        });
        screen.onActivity(a -> assertTrue(((MaterialToolbar) a.findViewById(R.id.hosts_sources_toolbar))
                .getMenu().performIdentifierAction(action, 0)));
    }

    private void dismiss(ActivityScenario<HomeActivity> screen, View dialog, Exit exit) throws Exception {
        switch (exit) {
            case CANCEL -> screen.onActivity(a -> assertTrue(dialog.getRootView()
                    .findViewById(android.R.id.button2).performClick()));
            case BACK -> input.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            case OUTSIDE -> tapAboveDialog(screen, dialog);
            case ROTATE -> {
                HomeActivity[] old = new HomeActivity[1];
                int[] target = new int[1];
                screen.onActivity(a -> {
                    old[0] = a;
                    boolean portrait = a.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
                    target[0] = portrait ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
                    a.setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                });
                await(screen, "recreated activity in rotated orientation", a -> a != old[0]
                        && a.getResources().getConfiguration().orientation == target[0]);
            }
        }
        await(screen, exit + " dismissed dialog and returned to Sources", a -> !dialog.isAttachedToWindow()
                && a.hasWindowFocus() && a.findViewById(R.id.hosts_sources_toolbar) != null
                && a.findViewById(R.id.hosts_sources_toolbar).isShown());
        drainDiskAndMain();
        assertEquals(exit + " changed profile data, active ID or schedule", profileBefore, prefs.getAll());
        assertEquals(exit + " changed source flags", sourcesBefore, sourceFlags());
        assertQueue(FilterSetUpdateService.WORK_NAME, Set.of(scheduled));
        assertQueue(SourceUpdateService.WORK_NAME_NOW, pending == null ? Set.of() : Set.of(pending));
    }

    private void assertQueue(String name, Set<UUID> expected) throws Exception {
        Set<UUID> actual = new HashSet<>();
        for (WorkInfo job : work.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)) {
            if (job.getState().isFinished()) continue;
            assertEquals(name, WorkInfo.State.ENQUEUED, job.getState());
            actual.add(job.getId());
        }
        assertEquals(name, expected, actual);
    }

    private void tapAboveDialog(ActivityScenario<HomeActivity> screen, View dialog) {
        int[] point = new int[2];
        screen.onActivity(a -> {
            Rect app = new Rect();
            a.getWindow().getDecorView().getWindowVisibleDisplayFrame(app);
            dialog.getRootView().getLocationOnScreen(point);
            point[0] = app.centerX();
            int top = point[1];
            point[1] = (app.top + top) / 2;
            assertTrue("Need tappable space above dialog", point[1] > app.top
                    && top - point[1] > ViewConfiguration.get(a).getScaledWindowTouchSlop());
        });
        tap(point);
    }

    private void tap(int[] point) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point[0], point[1], 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { input.sendPointerSync(event); } finally { event.recycle(); }
        }
    }

    private static void await(ActivityScenario<HomeActivity> screen, String description, Predicate<HomeActivity> ready) {
        boolean[] result = new boolean[1];
        waitFor(description, () -> {
            screen.onActivity(a -> result[0] = ready.test(a));
            return result[0];
        });
    }
}
