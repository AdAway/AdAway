package org.adaway.ui.hosts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.work.ListenableWorker.Result;
import androidx.work.WorkInfo;
import androidx.work.testing.TestListenableWorkerBuilder;

import org.adaway.AdAwayApplication;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.error.HostErrorException;
import org.adaway.model.source.SourceModel;
import org.adaway.model.vpn.VpnModel;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.source.SourceScheduleStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class FilterSetUpdateWorkerDueTest {
    private static final String SET = "Worker due fixture";
    private static final String CONTROL = "Unchanged due fixture";
    private static final String RENAMED = "Renamed due fixture";
    private static final String ENABLED = "content://org.adaway.test.hosts/success.txt?modified=123";
    private static final String DISABLED = "content://org.adaway.test.hosts/disabled-due.txt";
    private static final String OTHER = "content://org.adaway.test.hosts/success.txt?modified=124&fixture=due-set-edit";
    private static final long OVERDUE = 1L;

    private AdAwayApplication app;
    private SharedPreferences urls, sets;
    private HostsSourceDao dao;
    private Field sources, blocker;
    private Object previousSources, previousBlocker;
    private int enabledId;
    private String originalId;
    private boolean fixtureOwned;

    @Before
    public void setUp() throws Exception {
        app = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(app, "due worker setup");
        PreferenceHelper.setAbBlockMethod(app, AdBlockMethod.VPN);
        urls = app.getSharedPreferences("source_schedules", Context.MODE_PRIVATE);
        sets = app.getSharedPreferences("filter_sets", Context.MODE_PRIVATE);
        dao = AppDatabase.getInstance(app).hostsSourceDao();
        AppDatabase.getInstance(app).getOpenHelper().getWritableDatabase();
        ScheduleRegressionTestSupport.drainDiskAndMain();
        sources = modelField("sourceModel");
        blocker = modelField("adBlockModel");
        previousSources = sources.get(app);
        previousBlocker = blocker.get(app);
        fixtureOwned = true;
        assertTrue(sets.edit().clear().commit());
        assertTrue(urls.edit().clear().commit());
        FilterSetStore.setGlobalSchedule(app, FilterSetStore.SCHEDULE_OFF, 1, 0, 0);
        seed(dao, ENABLED, true);
        seed(dao, DISABLED, false);
        enabledId = dao.getByUrl(ENABLED).orElseThrow().getId();
        originalId = createDueSet(SET, ENABLED);
    }

    @After
    public void tearDown() throws Exception {
        if (!fixtureOwned) return;
        try {
            ScheduleRegressionTestSupport.drainDiskAndMain();
        } finally {
            sources.set(app, previousSources);
            blocker.set(app, previousBlocker);
            dao.getByUrl(ENABLED).ifPresent(dao::delete);
            dao.getByUrl(DISABLED).ifPresent(dao::delete);
            AppDatabase.getInstance(app).hostEntryDao().sync();
            assertTrue(urls.edit().clear().commit());
            assertTrue(sets.edit().clear().commit());
            InstrumentedTestState.resetForPassiveRootUi(app, "due worker teardown");
        }
    }

    private String createDueSet(String name, String url) {
        FilterSetStore.saveSet(app, name, Collections.singleton(url));
        FilterSetStore.setSchedule(app, name, FilterSetStore.SCHEDULE_DAILY, 1, 0, 0);
        FilterSetStore.setLastRun(app, name, OVERDUE);
        String id = FilterSetStore.getSetIdForDisplayName(app, name);
        assertNotNull(id);
        return id;
    }

    @Test
    public void connectivityStopDuringRetrievalLeavesDueSchedulesForNextWorker() throws Exception {
        assertTrue(urls.edit()
                .putInt("schedule_url_" + ENABLED, FilterSetStore.SCHEDULE_DAILY)
                .putLong("last_run_url_" + ENABLED, OVERDUE)
                .putInt("schedule_url_" + DISABLED, FilterSetStore.SCHEDULE_DAILY)
                .putLong("last_run_url_" + DISABLED, OVERDUE).commit());

        FilterSetUpdateWorker first = worker(app);
        int[] fetches = {0};
        int[] refreshes = {0};
        sources.set(app, new SourceModel(app) {
            @Override public boolean checkAndRetrieveHostsSources() {
                throw new AssertionError("A scoped schedule must not fetch all sources");
            }

            @Override public void retrieveHostsSources(List<Integer> ids) throws HostErrorException {
                assertEquals(Collections.singletonList(enabledId), ids);
                super.retrieveHostsSources(ids);
                if (++fetches[0] == 1) first.stop(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY);
            }
        });
        VpnModel vpn = new VpnModel(app) {
            @Override public boolean applyAfterBackgroundRefresh() throws HostErrorException {
                refreshes[0]++;
                return super.applyAfterBackgroundRefresh();
            }
            @Override public void apply() {
                throw new AssertionError("A scheduled refresh must never request VPN enable");
            }
        };
        blocker.set(app, vpn);

        Result stopped = first.doWork();
        assertTrue(first.isStopped());
        assertEquals("Stopped retrieval must not finalize the refresh", 0, refreshes[0]);
        assertEquals(Result.retry(), stopped);
        assertEquals(OVERDUE, FilterSetStore.getLastRun(app, SET));
        assertEquals(OVERDUE, urls.getLong("last_run_url_" + ENABLED, -1));
        assertEquals(OVERDUE, urls.getLong("last_run_url_" + DISABLED, -1));

        long beforeRetry = System.currentTimeMillis();
        assertEquals(Result.success(), worker(app).doWork());
        assertEquals(2, fetches[0]);
        assertEquals(1, refreshes[0]);
        assertEquals(org.adaway.db.entity.ListType.BLOCKED,
                vpn.getEntry("fresh-success.example").getType());
        long completed = FilterSetStore.getLastRun(app, SET);
        assertTrue(completed >= beforeRetry && completed <= System.currentTimeMillis());
        assertEquals(completed, urls.getLong("last_run_url_" + ENABLED, -1));
        assertEquals(2, dao.getByUrl(ENABLED).orElseThrow().getSize());
        HostsSource disabled = dao.getByUrl(DISABLED).orElseThrow();
        assertFalse(disabled.isEnabled());
        assertNull(disabled.getLocalModificationDate());
        assertEquals(OVERDUE, urls.getLong("last_run_url_" + DISABLED, -1));
    }

    @Test
    public void deletionDuringRetrievalDoesNotResurrectNameOrStampDeletedId() throws Exception {
        withHeldRetrieval(() -> assertTrue(FilterSetStore.deleteSet(app, SET)));
        assertEquals(Collections.singleton(CONTROL), FilterSetStore.getSetNames(app));
        assertNull(FilterSetStore.getSetIdForDisplayName(app, SET));
        assertEquals(0L, FilterSetStore.getLastRun(app, SET));
        assertFalse(sets.contains(FilterSetStore.profileValueKeyForTest("last_run_id_", originalId)));
    }

    @Test
    public void renameDuringRetrievalDoesNotRecreateOriginalName() throws Exception {
        long started = withHeldRetrieval(() -> assertTrue(FilterSetStore.renameSet(app, SET, RENAMED)));
        assertNull(FilterSetStore.getSetIdForDisplayName(app, SET));
        assertEquals(0L, FilterSetStore.getLastRun(app, SET));
        assertRenamedClock(started);
    }

    @Test
    public void renameAndReuseDuringRetrievalDoesNotCreditReplacement() throws Exception {
        long replacementClock = 17L;
        long started = withHeldRetrieval(() -> {
            assertTrue(FilterSetStore.renameSet(app, SET, RENAMED));
            // Same name, URLs and cadence: only the opaque identity distinguishes this set.
            assertFalse(originalId.equals(createDueSet(SET, ENABLED)));
            FilterSetStore.setLastRun(app, SET, replacementClock);
        });
        assertEquals(replacementClock, FilterSetStore.getLastRun(app, SET));
        assertRenamedClock(started);
    }

    private void assertRenamedClock(long started) {
        assertEquals(originalId, FilterSetStore.getSetIdForDisplayName(app, RENAMED));
        long lastRun = FilterSetStore.getLastRun(app, RENAMED);
        assertTrue("Renamed original must receive this run's credit: " + lastRun,
                lastRun >= started && lastRun <= System.currentTimeMillis());
    }

    @Test
    public void changedUrlsDuringRetrievalLeaveOriginalClockDue() throws Exception {
        assertFalse(dao.getByUrl(OTHER).isPresent());
        seed(dao, OTHER, true);
        try {
            withHeldRetrieval(() -> FilterSetStore.saveSet(app, SET, Collections.singleton(OTHER)));
            assertEquals(originalId, FilterSetStore.getSetIdForDisplayName(app, SET));
            assertEquals(Collections.singleton(OTHER), FilterSetStore.getSetUrls(app, SET));
            assertNull(dao.getByUrl(OTHER).orElseThrow().getLocalModificationDate());
            assertEquals(OVERDUE, FilterSetStore.getLastRun(app, SET));
        } finally {
            dao.getByUrl(OTHER).ifPresent(dao::delete);
        }
    }

    @Test
    public void changedCadenceDuringRetrievalLeavesEditedScheduleDue() throws Exception {
        withHeldRetrieval(() -> FilterSetStore.setSchedule(app, SET, FilterSetStore.SCHEDULE_WEEKLY,
                1, 0, 0));
        assertEquals(originalId, FilterSetStore.getSetIdForDisplayName(app, SET));
        assertEquals(FilterSetStore.SCHEDULE_WEEKLY, FilterSetStore.getSchedule(app, SET));
        assertEquals(OVERDUE, FilterSetStore.getLastRun(app, SET));
    }

    @Test
    public void dueSetImportsSourceWithoutAdvancingItsNotDueUrlSchedule() throws Exception {
        SourceScheduleStore.save(app, ENABLED, FilterSetStore.SCHEDULE_DAILY, 1, 0, 0);
        long future = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        String key = "last_run_url_" + ENABLED;
        assertTrue(urls.edit().putLong(key, future).commit());
        long started = withHeldRetrieval(() -> assertEquals(future, urls.getLong(key, -1L)));
        assertEquals(originalId, FilterSetStore.getSetIdForDisplayName(app, SET));
        long completed = FilterSetStore.getLastRun(app, SET);
        assertTrue(completed >= started && completed <= System.currentTimeMillis());
        assertEquals("Set membership is not an independently due URL", future, urls.getLong(key, -1L));
    }

    private Map<String, String> idsByName() {
        Map<String, String> ids = new HashMap<>();
        for (String name : FilterSetStore.getSetNames(app)) {
            String id = FilterSetStore.getSetIdForDisplayName(app, name);
            assertNotNull(name, id);
            ids.put(name, id);
        }
        return ids;
    }

    private long withHeldRetrieval(Runnable edit) throws Exception {
        String controlId = createDueSet(CONTROL, ENABLED);
        assertFalse(originalId.equals(controlId));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        sources.set(app, new SourceModel(app) {
            @Override public boolean checkAndRetrieveHostsSources() {
                throw new AssertionError("A named set must not trigger a global refresh");
            }

            @Override public void retrieveHostsSources(List<Integer> ids) throws HostErrorException {
                entered.countDown();
                try {
                    assertTrue("Held import was not released", release.await(15, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                assertEquals(Collections.singletonList(enabledId), ids);
                super.retrieveHostsSources(ids);
            }
        });
        blocker.set(app, new VpnModel(app) {
            @Override public void apply() {
                throw new AssertionError("A scheduled refresh must never request VPN enable");
            }
        });
        FilterSetUpdateWorker due = worker(app);
        FutureTask<Result> result = new FutureTask<>(due::doWork);
        Thread runner = new Thread(result, "held-due-set-worker");
        long started = System.currentTimeMillis();
        runner.start();
        Map<String, String> expectedIds;
        try {
            assertTrue("Worker never reached scoped retrieval", entered.await(10, TimeUnit.SECONDS));
            assertEquals(OVERDUE, FilterSetStore.getLastRun(app, SET));
            assertEquals(OVERDUE, FilterSetStore.getLastRun(app, CONTROL));
            edit.run();
            expectedIds = idsByName();
        } finally {
            release.countDown();
            runner.join(TimeUnit.SECONDS.toMillis(30));
            assertFalse("Worker did not finish after release", runner.isAlive());
        }
        assertEquals(Result.success(), result.get());
        assertEquals("Completion must preserve every name-to-ID mapping", expectedIds, idsByName());
        assertEquals(2, dao.getByUrl(ENABLED).orElseThrow().getSize());
        assertEquals(controlId, FilterSetStore.getSetIdForDisplayName(app, CONTROL));
        long controlClock = FilterSetStore.getLastRun(app, CONTROL);
        assertTrue("Unchanged due set must receive credit",
                controlClock >= started && controlClock <= System.currentTimeMillis());
        return started;
    }

    private static Field modelField(String name) throws ReflectiveOperationException {
        Field field = AdAwayApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static FilterSetUpdateWorker worker(Context context) {
        return TestListenableWorkerBuilder.from(context, FilterSetUpdateWorker.class).build();
    }

    private static void seed(HostsSourceDao dao, String url, boolean enabled) {
        HostsSource source = new HostsSource();
        source.setLabel(url);
        source.setUrl(url);
        source.setEnabled(enabled);
        dao.insert(source);
    }
}
