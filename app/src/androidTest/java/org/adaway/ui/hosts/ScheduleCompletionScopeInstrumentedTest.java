package org.adaway.ui.hosts;

import static org.adaway.ui.hosts.FilterSetStore.SCHEDULE_DAILY;
import static org.adaway.ui.hosts.FilterSetStore.SCHEDULE_OFF;
import static org.adaway.ui.hosts.FilterSetStore.SCHEDULE_WEEKLY;
import static org.adaway.util.Constants.PREFS_FILTER_SETS;
import static org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.work.ListenableWorker.Result;
import androidx.work.testing.TestListenableWorkerBuilder;

import org.adaway.AdAwayApplication;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.source.SourceModel;
import org.adaway.model.vpn.VpnModel;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.source.SourceScheduleStore;
import org.adaway.ui.source.SourceScheduleTestSupport;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@RunWith(AndroidJUnit4.class)
public class ScheduleCompletionScopeInstrumentedTest {
    private static final String CONTROL = "https://completion-scope.invalid/control";
    private static final String EDITED = "https://completion-scope.invalid/edited";
    private static final long OVERDUE = 1L;

    private AdAwayApplication app;
    private HostsSourceDao dao;
    private SharedPreferences urls, sets;
    private Field sources, blocker;
    private Object previousSources, previousBlocker;
    private final List<HostsSource> fixtures = new ArrayList<>();
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private int globalFetches, scopedFetches, refreshes;
    private List<Integer> fetchedIds;

    @Before public void setUp() throws Exception {
        app = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(app, "schedule completion setup");
        PreferenceHelper.setAbBlockMethod(app, AdBlockMethod.VPN);
        dao = AppDatabase.getInstance(app).hostsSourceDao();
        AppDatabase.getInstance(app).getOpenHelper().getWritableDatabase();
        ScheduleRegressionTestSupport.drainDiskAndMain();
        urls = app.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE);
        sets = app.getSharedPreferences(PREFS_FILTER_SETS, Context.MODE_PRIVATE);
        assertTrue(urls.edit().clear().commit());
        assertTrue(sets.edit().clear().commit());
        FilterSetStore.setGlobalSchedule(app, SCHEDULE_OFF, 1, 0, 0);
        sources = modelField("sourceModel");
        previousSources = sources.get(app);
        blocker = modelField("adBlockModel");
        previousBlocker = blocker.get(app);
        // Only retrieval and protection are doubles; doWork reads Room and both real stores.
        sources.set(app, new SourceModel(app) {
            @Override public boolean checkAndRetrieveHostsSources() {
                globalFetches++;
                holdRetrieval();
                return true;
            }

            @Override public void retrieveHostsSources(List<Integer> ids) {
                scopedFetches++;
                fetchedIds = new ArrayList<>(ids);
                holdRetrieval();
            }
        });
        blocker.set(app, new VpnModel(app) {
            @Override public boolean applyAfterBackgroundRefresh() {
                refreshes++;
                return true;
            }

            @Override public void apply() {
                throw new AssertionError("Schedule completion must not start protection");
            }
        });
    }

    @After public void tearDown() throws Exception {
        try {
            if (sources != null) sources.set(app, previousSources);
            if (blocker != null) blocker.set(app, previousBlocker);
        } finally {
            for (HostsSource source : fixtures) dao.delete(source);
            if (urls != null) assertTrue(urls.edit().clear().commit());
            if (sets != null) assertTrue(sets.edit().clear().commit());
            InstrumentedTestState.resetForPassiveRootUi(app, "schedule completion teardown");
        }
    }

    @Test public void disabledUrlClockIsNotRecreatedAtCompletion() throws Exception {
        checkUrlEdit(SCHEDULE_OFF);
    }

    @Test public void rescheduledUrlDoesNotReceiveOldCompletion() throws Exception {
        checkUrlEdit(SCHEDULE_DAILY);
    }

    private void checkUrlEdit(int newSchedule) throws Exception {
        seedDueUrl(CONTROL, OVERDUE);
        // On a first run, changing only the minute leaves last-run absent on both sides.
        boolean hadClock = newSchedule == SCHEDULE_OFF;
        seedDueUrl(EDITED, hadClock ? OVERDUE : 0L);
        String key = "last_run_url_" + EDITED;
        long started = withHeldRetrieval(false, () -> {
            assertEquals(hadClock ? OVERDUE : -1L, urlClock(EDITED));
            SourceScheduleStore.save(app, EDITED, newSchedule, 1, 0, 15);
            assertFalse("Edited schedule must have no last-run before release", urls.contains(key));
        });
        assertCredited("Unchanged URL", started, urlClock(CONTROL));
        assertEquals(newSchedule, urls.getInt("schedule_url_" + EDITED, -1));
        if (newSchedule != SCHEDULE_OFF) assertEquals(15, urls.getInt("minute_url_" + EDITED, -1));
        assertFalse("Old retrieval stamped the edited URL", urls.contains(key));
    }

    @Test public void firstDownloadOffThenIdenticalOnDoesNotCreditReplacement() throws Exception {
        checkFirstDownloadReplacement(() -> {
            SourceScheduleStore.save(app, EDITED, SCHEDULE_OFF, 1, 0, 0);
            assertEquals(SCHEDULE_OFF, urls.getInt("schedule_url_" + EDITED, -1));
            SourceScheduleStore.save(app, EDITED, SCHEDULE_DAILY, 1, 0, 0);
        });
    }

    @Test public void firstDownloadDeleteThenReaddDoesNotCreditReplacement() throws Exception {
        checkFirstDownloadReplacement(() -> {
            HostsSource old = dao.getByUrl(EDITED).orElseThrow();
            SourceScheduleTestSupport.deleteScheduledSource(app, dao, old);
            for (String key : urls.getAll().keySet()) {
                assertFalse("Deleted URL retained " + key, key.endsWith(EDITED));
            }
            seedDueUrl(EDITED, 0L);
            assertTrue("Expected a replacement Room row",
                    old.getId() != dao.getByUrl(EDITED).orElseThrow().getId());
        });
    }

    private void checkFirstDownloadReplacement(Runnable replace) throws Exception {
        seedDueUrl(EDITED, 0L);
        insertEnabledSource(CONTROL);
        // A never-run URL is due immediately. Keep its next weekly slot away from the retry.
        int weekday = ZonedDateTime.now().plusDays(3).getDayOfWeek().getValue();
        SourceScheduleStore.save(app, CONTROL, SCHEDULE_WEEKLY, weekday, 0, 0);
        long started = withHeldRetrieval(false, () -> {
            assertEquals(-1L, urlClock(CONTROL));
            assertEquals(-1L, urlClock(EDITED));
            replace.run();
            assertEquals(SCHEDULE_DAILY, urls.getInt("schedule_url_" + EDITED, -1));
            assertEquals(-1L, urlClock(EDITED));
        });
        long controlClock = urlClock(CONTROL);
        assertCredited("Unchanged first download", started, controlClock);
        assertFalse("Old retrieval stamped the replacement", urls.contains("last_run_url_" + EDITED));

        long nextRun = System.currentTimeMillis();
        assertEquals(Result.success(), worker().doWork());
        assertEquals(0, globalFetches);
        assertEquals(2, scopedFetches);
        assertEquals(Collections.singletonList(dao.getByUrl(EDITED).orElseThrow().getId()), fetchedIds);
        assertEquals(2, refreshes);
        assertCredited("Replacement's own download", nextRun, urlClock(EDITED));
        assertEquals(controlClock, urlClock(CONTROL));
    }

    @Test public void firstDownloadNoOpSaveStillCreditsBothUrls() throws Exception {
        // Simulate an existing installation: CONTROL has no edit token or prior clock.
        insertEnabledSource(CONTROL);
        assertTrue(urls.edit().putInt("schedule_url_" + CONTROL, SCHEDULE_DAILY).commit());
        seedDueUrl(EDITED, 0L);
        Map<String, Object> expected = new HashMap<>(urls.getAll());
        long started = withHeldRetrieval(false, () ->
                SourceScheduleStore.save(app, EDITED, SCHEDULE_DAILY, 1, 0, 0));
        assertCredited("Untouched legacy schedule", started, urlClock(CONTROL));
        assertEquals("Identical save must receive the same run's credit", urlClock(CONTROL), urlClock(EDITED));
        expected.put("last_run_url_" + CONTROL, urlClock(CONTROL));
        expected.put("last_run_url_" + EDITED, urlClock(EDITED));
        assertEquals("Only the due clocks should change", expected, urls.getAll());
    }

    @Test public void disabledGlobalClockIsNotRecreatedAtCompletion() throws Exception {
        seedDueGlobalAndControl();
        long started = withHeldRetrieval(true, () -> {
            FilterSetStore.setGlobalSchedule(app, SCHEDULE_OFF, 1, 0, 0);
            assertFalse(FilterSetStore.isGlobalScheduleEnabled(app));
            assertEquals(0L, FilterSetStore.getGlobalLastRun(app));
        });
        assertCredited("Unchanged URL", started, urlClock(CONTROL));
        assertFalse(FilterSetStore.isGlobalScheduleEnabled(app));
        assertEquals(0L, FilterSetStore.getGlobalLastRun(app));
    }

    @Test public void rescheduledGlobalKeepsItsNewClockAtCompletion() throws Exception {
        seedDueGlobalAndControl();
        AtomicLong editedClock = new AtomicLong();
        long started = withHeldRetrieval(true, () -> {
            // The editor and old worker both use wall time. Make their stamps distinguishable.
            long enteredAt = System.currentTimeMillis();
            ScheduleRegressionTestSupport.waitFor("a distinct edit timestamp",
                    () -> System.currentTimeMillis() > enteredAt);
            FilterSetStore.setGlobalSchedule(app, SCHEDULE_DAILY, 1, 0, 15);
            editedClock.set(FilterSetStore.getGlobalLastRun(app));
            assertTrue(editedClock.get() > enteredAt);
            ScheduleRegressionTestSupport.waitFor("a distinct completion timestamp",
                    () -> System.currentTimeMillis() > editedClock.get());
        });
        assertCredited("Unchanged URL", started, urlClock(CONTROL));
        assertEquals(15, FilterSetStore.getGlobalMinute(app));
        assertEquals("Old retrieval replaced the editor's baseline", editedClock.get(),
                FilterSetStore.getGlobalLastRun(app));
    }

    @Test public void unchangedDueGlobalAndUrlBothReceiveCompletion() throws Exception {
        seedDueGlobalAndControl();
        long started = withHeldRetrieval(true, () -> {
            assertEquals(OVERDUE, FilterSetStore.getGlobalLastRun(app));
            assertEquals(OVERDUE, urlClock(CONTROL));
        });
        assertCredited("Unchanged global", started, FilterSetStore.getGlobalLastRun(app));
        assertCredited("Unchanged URL", started, urlClock(CONTROL));
    }

    @Test public void zeroLastRunGlobalWaitsForFirstFutureSlotWithoutFetching() {
        ZonedDateTime slot = ZonedDateTime.now().plusDays(3).withHour(12).withMinute(0)
                .withSecond(0).withNano(0);
        int weekday = slot.getDayOfWeek().getValue();
        FilterSetStore.setGlobalSchedule(app, SCHEDULE_WEEKLY, weekday, 12, 0);
        FilterSetStore.setGlobalLastRun(app, 0L);
        assertTrue(FilterSetStore.isGlobalScheduleEnabled(app));
        release.countDown();
        long started = System.currentTimeMillis();
        assertEquals(Result.success(), worker().doWork());
        long baseline = FilterSetStore.getGlobalLastRun(app);
        assertCredited("First evaluation must initialize the global baseline", started, baseline);
        long next = slot.toInstant().toEpochMilli();
        assertFalse(FilterSetStore.isDueByWallClock(next - 1, baseline, SCHEDULE_WEEKLY, weekday, 12, 0));
        assertTrue(FilterSetStore.isDueByWallClock(next, baseline, SCHEDULE_WEEKLY, weekday, 12, 0));
        assertEquals(Result.success(), worker().doWork());
        assertEquals(baseline, FilterSetStore.getGlobalLastRun(app));
        assertEquals(0, globalFetches);
        assertEquals(0, scopedFetches);
        assertEquals(0, refreshes);
    }

    private void seedDueGlobalAndControl() {
        seedDueUrl(CONTROL, OVERDUE);
        FilterSetStore.setGlobalSchedule(app, SCHEDULE_DAILY, 1, 0, 0);
        FilterSetStore.setGlobalLastRun(app, OVERDUE);
    }

    private void seedDueUrl(String url, long lastRun) {
        insertEnabledSource(url);
        SourceScheduleStore.save(app, url, SCHEDULE_DAILY, 1, 0, 0);
        if (lastRun > 0) assertTrue(urls.edit().putLong("last_run_url_" + url, lastRun).commit());
    }

    private void insertEnabledSource(String url) {
        assertFalse(dao.getByUrl(url).isPresent());
        HostsSource source = new HostsSource();
        source.setLabel(url);
        source.setUrl(url);
        source.setEnabled(true);
        dao.insert(source);
        fixtures.add(dao.getByUrl(url).orElseThrow());
    }

    private long urlClock(String url) {
        return urls.getLong("last_run_url_" + url, -1L);
    }

    private void holdRetrieval() {
        entered.countDown();
        try {
            assertTrue("Test did not release retrieval", release.await(30, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private long withHeldRetrieval(boolean global, Runnable edit) throws Exception {
        FutureTask<Result> result = new FutureTask<>(worker()::doWork);
        Thread runner = new Thread(result, "held-schedule-completion");
        long started = System.currentTimeMillis();
        runner.start();
        try {
            assertTrue("Worker did not reach retrieval", entered.await(10, TimeUnit.SECONDS));
            assertEquals(global ? 1 : 0, globalFetches);
            assertEquals(global ? 0 : 1, scopedFetches);
            if (!global) {
                List<Integer> expected = new ArrayList<>();
                for (HostsSource fixture : fixtures) expected.add(fixture.getId());
                assertEquals(expected.size(), fetchedIds.size());
                assertEquals(new HashSet<>(expected), new HashSet<>(fetchedIds));
            }
            assertEquals(0, refreshes);
            edit.run();
        } finally {
            release.countDown();
            runner.join(TimeUnit.SECONDS.toMillis(15));
            assertFalse("Worker did not finish after release", runner.isAlive());
        }
        assertEquals(Result.success(), result.get());
        assertEquals(global ? 1 : 0, globalFetches);
        assertEquals(global ? 0 : 1, scopedFetches);
        assertEquals(1, refreshes);
        return started;
    }

    private FilterSetUpdateWorker worker() {
        return TestListenableWorkerBuilder.from(app, FilterSetUpdateWorker.class).build();
    }

    private static void assertCredited(String description, long started, long actual) {
        assertTrue(description + ": expected current timestamp, got " + actual,
                actual >= started && actual <= System.currentTimeMillis());
    }

    private static Field modelField(String name) throws ReflectiveOperationException {
        Field field = AdAwayApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
