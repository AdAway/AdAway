package org.adaway.ui.discover;

import static org.adaway.db.entity.ListType.ALLOWED;
import static org.adaway.db.entity.ListType.BLOCKED;
import static org.adaway.model.adblocking.AdBlockMethod.ROOT;
import static org.adaway.model.adblocking.AdBlockMethod.VPN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.platform.view.inspector.WindowInspectorCompat;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.RuleKind;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.source.FilterListCatalog;
import org.adaway.model.source.FilterListsDirectoryApi;
import org.adaway.model.source.SourceApplyState;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.model.vpn.VpnModel;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

@RunWith(AndroidJUnit4.class)
public class DiscoverUnsubscribeRuntimeInstrumentedTest {
    private static final int SOURCE_ID = 840101;
    private static final int SECOND_SOURCE_ID = 840102;
    private static final int UNRELATED_SOURCE_ID = 840103;
    private static final int LIST_ID = 701;
    private static final int SWITCH_LIST_ID = 702;
    private static final String SWITCH_NAME = "Telemetry hosts";
    private static final String SWITCH_URL = "https://second.invalid/hosts";
    private static final String SWITCH_SUMMARY = "{\"id\":" + SWITCH_LIST_ID
            + ",\"name\":\"" + SWITCH_NAME + "\",\"syntaxIds\":[1]}";
    private static final String HOST = "discover-unsubscribe.invalid";
    private static final String SECOND_HOST = "second.discover-unsubscribe.invalid";
    private static final String UNRELATED_HOST = "unrelated.discover-unsubscribe.invalid";
    private static final long TIMEOUT_MS = 10_000;

    private AdAwayApplication application;
    private AppDatabase database;
    private SourceModel previousSourceModel;
    private AdBlockModel previousAdBlockModel;
    private RecordingSourceModel sourceModel;
    private RecordingVpnModel vpnModel;
    private String sourceUrl;

    @Before
    public void setUp() throws Exception {
        application = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(application, "set up Discover unsubscribe");
        database = AppDatabase.getInstance(application);
        database.getOpenHelper().getWritableDatabase();
        drainDiskIo();
        database.hostsSourceDao().deleteAll();
        previousSourceModel = application.getSourceModel();
        previousAdBlockModel = application.getAdBlockModel();
        sourceModel = new RecordingSourceModel(application);
        setApplicationField("sourceModel", sourceModel);
        sourceUrl = FilterListCatalog.getAll().get(0).url;
        seedSource(SOURCE_ID, sourceUrl, HOST, LIST_ID);
        seedSource(SECOND_SOURCE_ID, SWITCH_URL, SECOND_HOST, SWITCH_LIST_ID);
        seedSource(UNRELATED_SOURCE_ID, "https://unrelated.invalid/hosts", UNRELATED_HOST, null);
        sourceModel.syncHostEntries();
        sourceModel.syncCount.set(0);
        seedDirectoryCache("{\"id\":701,\"name\":\"First removal test\",\"syntaxIds\":[1]},"
                + "{\"id\":702,\"name\":\"Second removal test\",\"syntaxIds\":[1]}");
    }

    @After
    public void tearDown() throws Exception {
        if (sourceModel != null) sourceModel.releaseSync.countDown();
        drainDiskIo();
        if (application != null) {
            setApplicationField("sourceModel", previousSourceModel);
            setApplicationField("adBlockModel", previousAdBlockModel);
            database.hostsSourceDao().deleteAll();
            previousSourceModel.syncHostEntries();
            assertTrue(application.getSharedPreferences("filterlists_cache", Context.MODE_PRIVATE)
                    .edit().clear().commit());
            InstrumentedTestState.resetForPassiveRootUi(application,
                    "tear down Discover unsubscribe");
        }
    }

    @Test
    public void daoOnlyDeletionLeavesPrimedVpnDecisionBlocked() throws Exception {
        primeVpnCache();
        database.hostsSourceDao().delete(database.hostsSourceDao()
                .getById(SOURCE_ID).orElseThrow());
        assertEquals(ALLOWED, database.hostEntryDao().resolveEntry(HOST).getType());
        assertEquals("DAO deletion alone leaves a live cached decision blocked",
                BLOCKED, vpnModel.getEntry(HOST).getType());
        sourceModel.syncHostEntries();
        assertEquals(ALLOWED, vpnModel.getEntry(HOST).getType());
    }

    @Test
    public void singleUnsubscribeClearsRuntimeAndPrimedVpnCacheWithoutStartingVpn()
            throws Exception {
        DiscoverFilterListsFragment fragment = new DiscoverFilterListsFragment();
        try (ActivityScenario<HomeActivity> scenario = mount(fragment)) {
            primeVpnCache();
            scenario.onActivity(activity -> removeSingle(fragment));
            assertRemoved(SOURCE_ID, HOST);
            assertKept(SECOND_SOURCE_ID, SECOND_HOST);
            waitForApplyAction(scenario);
            assertEquals(1, sourceModel.syncCount.get());
            assertEquals(0, vpnModel.applyCount.get());
            assertEquals(0, sourceModel.networkRequests.get());
        }
    }

    @Test
    public void bulkUnsubscribeRebuildsOnceAndKeepsNonDirectorySource() throws Exception {
        DiscoverFilterListsFragment fragment = new DiscoverFilterListsFragment();
        try (ActivityScenario<HomeActivity> scenario = mount(fragment)) {
            primeVpnCache();
            scenario.onActivity(activity -> removeBulk(fragment, true));
            assertRemoved(SOURCE_ID, HOST);
            assertRemoved(SECOND_SOURCE_ID, SECOND_HOST);
            assertKept(UNRELATED_SOURCE_ID, UNRELATED_HOST);
            waitForApplyAction(scenario);
            assertEquals("Bulk removal should rebuild only once", 1, sourceModel.syncCount.get());
            assertEquals(0, vpnModel.applyCount.get());
            assertEquals(0, sourceModel.networkRequests.get());
        }
    }

    @Test
    public void selectedUnsubscribeLeavesUnselectedDirectorySourceBlocking() throws Exception {
        DiscoverFilterListsFragment fragment = new DiscoverFilterListsFragment();
        try (ActivityScenario<HomeActivity> scenario = mount(fragment)) {
            primeVpnCache();
            sourceModel.pauseSync = true;
            scenario.onActivity(activity -> {
                ((android.widget.CompoundButton) activity.findViewById(
                        R.id.filterlistsShowSubscribedSwitch)).setChecked(true);
                RecyclerView recycler = activity.findViewById(R.id.filterlistsRecyclerView);
                assertEquals(2, recycler.getAdapter().getItemCount());
                RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(0);
                assertNotNull(holder);
                TextView name = holder.itemView.findViewById(R.id.filterlistsItemName);
                assertEquals("First removal test", name.getText().toString());
                MaterialCheckBox selected = holder.itemView
                        .findViewById(R.id.filterlistsItemSelectionCheckBox);
                selected.setChecked(true);
                removeBulk(fragment, false);
            });
            try {
                assertTrue(sourceModel.syncEntered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                UiEvidence.capture(application, "discover-removal-during-rebuild");
                waitFor("surviving subscription to be bound during rebuild", () -> {
                    AtomicBoolean bound = new AtomicBoolean();
                    scenario.onActivity(activity -> {
                        RecyclerView recycler = activity.findViewById(R.id.filterlistsRecyclerView);
                        assertEquals("Committed removal must not wait for rule synchronization",
                                1, recycler.getAdapter().getItemCount());
                        RecyclerView.ViewHolder only = recycler.findViewHolderForAdapterPosition(0);
                        if (only == null || recycler.hasPendingAdapterUpdates()) return;
                        TextView name = only.itemView.findViewById(R.id.filterlistsItemName);
                        assertTrue(name.isShown());
                        assertEquals("Second removal test", name.getText().toString());
                        bound.set(true);
                    });
                    return bound.get();
                });
            } finally {
                sourceModel.releaseSync.countDown();
            }
            assertRemoved(SOURCE_ID, HOST);
            assertKept(SECOND_SOURCE_ID, SECOND_HOST);
            assertKept(UNRELATED_SOURCE_ID, UNRELATED_HOST);
            waitForApplyAction(scenario);
            assertEquals(1, sourceModel.syncCount.get());
        }
    }

    @Test
    public void catalogRemovalClearsRuntimeAndPrimedVpnCache() throws Exception {
        DiscoverCatalogFragment fragment = new DiscoverCatalogFragment();
        try (ActivityScenario<HomeActivity> scenario = mount(fragment)) {
            primeVpnCache();
            scenario.onActivity(activity -> removeCatalog(fragment));
            assertRemoved(SOURCE_ID, HOST);
            assertKept(SECOND_SOURCE_ID, SECOND_HOST);
            waitForApplyAction(scenario);
            assertEquals(1, sourceModel.syncCount.get());
            assertEquals(0, vpnModel.applyCount.get());
        }
    }

    @Test
    public void rootApplyInstallsPostRemovalConfigurationWithoutDownloadingSources()
            throws Exception {
        DiscoverCatalogFragment fragment = new DiscoverCatalogFragment();
        try (ActivityScenario<HomeActivity> scenario = mount(fragment)) {
            RecordingRootModel rootModel = new RecordingRootModel(application);
            setApplicationField("adBlockModel", rootModel);
            scenario.onActivity(activity -> removeCatalog(fragment));
            waitForApplyAction(scenario);
            scenario.onActivity(activity -> activity.findViewById(
                    com.google.android.material.R.id.snackbar_action).performClick());
            waitFor("root configuration applied", () -> rootModel.applyCount.get() == 1);
            assertFalse("Removed rule must not be included in root installation",
                    rootModel.installedRemovedHost);
            assertTrue("Unrelated rule must still be installed", rootModel.installedUnrelatedHost);
            assertEquals(2, sourceModel.syncCount.get());
            assertEquals(0, sourceModel.networkRequests.get());
        }
    }

    @Test
    public void singleUnsubscribeStillSynchronizesAfterViewIsDestroyed() throws Exception {
        assertDetachedRemoval(new DiscoverFilterListsFragment());
    }

    @Test
    public void catalogRemovalStillSynchronizesAfterViewIsDestroyed() throws Exception {
        assertDetachedRemoval(new DiscoverCatalogFragment());
    }

    @Test
    public void singleSwitchMissingUrlRollsBackAndRetries() throws Exception {
        assertFailedSwitchRetries(false);
    }

    @Test
    public void singleSwitchFailedLookupRollsBackAndRetries() throws Exception {
        assertFailedSwitchRetries(true);
    }

    private void assertFailedSwitchRetries(boolean failLookup) throws Exception {
        database.hostsSourceDao().delete(database.hostsSourceDao()
                .getById(SECOND_SOURCE_ID).orElseThrow());
        sourceModel.syncHostEntries();
        String before = SourceApplyState.fingerprint(database.hostsSourceDao().getAll());
        AtomicInteger lookups = new AtomicInteger();
        AtomicBoolean recovered = new AtomicBoolean();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        sourceModel.client = new OkHttpClient.Builder().addInterceptor(chain -> {
            if (!("/lists/" + SWITCH_LIST_ID).equals(chain.request().url().encodedPath())) {
                throw new IOException("Unexpected fixture request: " + chain.request().url());
            }
            lookups.incrementAndGet();
            String body = "{\"viewUrls\":[]}";
            if (recovered.get()) {
                body = "{\"viewUrls\":[{\"url\":\"" + SWITCH_URL + "\"}]}";
            } else {
                entered.countDown();
                try {
                    if (!release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        throw new AssertionError("Detail lookup was not released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                if (failLookup) throw new IOException("Fixture lookup unavailable");
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(body,
                            MediaType.get("application/json"))).build();
        }).build();

        try (ActivityScenario<HomeActivity> scenario = launchSingleFilter()) {
            tapCenter(awaitSwitch(scenario, false));
            try {
                assertTrue("Switch did not request list details",
                        entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                scenario.onActivity(activity -> assertTrue(
                        activity.findViewById(R.id.filterlistsProgress).isShown()));
            } finally {
                release.countDown();
            }
            int error = failLookup ? R.string.filterlists_update_subscription_failed
                    : R.string.filterlists_no_direct_download_url;
            waitForUi(scenario, "single subscription error and progress end", activity -> {
                TextView snack = activity.findViewById(com.google.android.material.R.id.snackbar_text);
                return snack != null && snack.isShown()
                        && activity.getString(error).contentEquals(snack.getText())
                        && activity.findViewById(R.id.filterlistsProgress).getVisibility() == View.GONE;
            });
            awaitSwitch(scenario, false);
            assertFailedMembership(before);
            scenario.recreate();
            Rect retry = awaitSwitch(scenario, false);
            assertFailedMembership(before);
            assertEquals("No automatic retry", 1, lookups.get());

            recovered.set(true);
            tapCenter(retry);
            waitFor("retried source inserted",
                    () -> database.hostsSourceDao().getByUrl(SWITCH_URL).isPresent());
            awaitSwitch(scenario, true);
            int addedId = assertRetriedMembership(before);
            List<WorkInfo> updates = work(SourceUpdateService.WORK_NAME_NOW);
            assertEquals("One immediate source update for the successful retry", 1, updates.size());
            UUID update = updates.get(0).getId();
            scenario.recreate();
            awaitSwitch(scenario, true);
            assertEquals(addedId, assertRetriedMembership(before));
            updates = work(SourceUpdateService.WORK_NAME_NOW);
            assertEquals(1, updates.size());
            assertEquals(update, updates.get(0).getId());
            assertTrue(work(FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME).isEmpty());
            assertEquals("One failed lookup and one manual retry", 2, lookups.get());
        } finally {
            release.countDown();
            // Retire the real update request before restoring the application's live source model.
            WorkManager.getInstance(application).cancelUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                    .getResult().get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void assertFailedMembership(String before) throws Exception {
        assertEquals(before, SourceApplyState.fingerprint(database.hostsSourceDao().getAll()));
        assertFalse(database.hostsSourceDao().getByUrl(SWITCH_URL).isPresent());
        assertTrue(database.hostsSourceDao().getAll().stream()
                .noneMatch(s -> Integer.valueOf(SWITCH_LIST_ID).equals(s.getFilterListId())));
        assertNoSubscriptionWork();
    }

    private int assertRetriedMembership(String before) {
        HostsSource added = database.hostsSourceDao().getByUrl(SWITCH_URL).orElseThrow();
        assertEquals(Integer.valueOf(SWITCH_LIST_ID), added.getFilterListId());
        assertEquals(SWITCH_URL, added.getFilterListSelectedUrl());
        assertEquals(SWITCH_NAME, added.getLabel());
        assertTrue(added.isEnabled());
        List<HostsSource> others = database.hostsSourceDao().getAll().stream()
                .filter(s -> s.getId() != added.getId()).collect(Collectors.toList());
        assertEquals("Only the target source may change", before, SourceApplyState.fingerprint(others));
        return added.getId();
    }

    private enum Dismiss { CANCEL, BACK, OUTSIDE }

    @Test
    public void singleRemovalCancelKeepsSubscription() throws Exception {
        assertSingleRemovalDismissed(Dismiss.CANCEL);
    }

    @Test
    public void singleRemovalBackKeepsSubscription() throws Exception {
        assertSingleRemovalDismissed(Dismiss.BACK);
    }

    @Test
    public void singleRemovalOutsideKeepsSubscription() throws Exception {
        assertSingleRemovalDismissed(Dismiss.OUTSIDE);
    }

    private void assertSingleRemovalDismissed(Dismiss dismiss) throws Exception {
        String before = SourceApplyState.fingerprint(database.hostsSourceDao().getAll());
        try (ActivityScenario<HomeActivity> scenario = launchSingleFilter()) {
            primeVpnCache();
            tapCenter(awaitSwitch(scenario, true));
            waitForUi(scenario, "focused removal confirmation for " + SWITCH_NAME, activity -> {
                View dialog = removalDialog(activity);
                return dialog != null && dialog.isLaidOut() && dialog.hasWindowFocus();
            });
            if (dismiss == Dismiss.BACK) {
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            } else if (dismiss == Dismiss.CANCEL) {
                scenario.onActivity(activity -> {
                    TextView cancel = removalDialog(activity).findViewById(android.R.id.button2);
                    assertEquals(activity.getString(R.string.button_cancel), cancel.getText().toString());
                    assertTrue(cancel.performClick());
                });
            } else {
                Rect outside = new Rect();
                scenario.onActivity(activity -> {
                    View dialog = removalDialog(activity);
                    activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(outside);
                    int[] origin = new int[2];
                    dialog.getLocationOnScreen(origin);
                    int clearance = ViewConfiguration.get(activity).getScaledWindowTouchSlop() + 1;
                    int above = origin[1] - clearance;
                    int below = origin[1] + dialog.getHeight() + clearance;
                    if (above - outside.top > outside.bottom - below) outside.bottom = above;
                    else outside.top = below;
                    assertFalse("No app touch area beyond the dialog's touch slop", outside.isEmpty());
                });
                tapCenter(outside);
            }
            waitForUi(scenario, "dialog dismissed back to Discover", activity ->
                    activity.hasWindowFocus() && removalDialog(activity) == null);
            awaitSwitch(scenario, true);
            assertCancellationHadNoEffect(before);
            scenario.recreate();
            awaitSwitch(scenario, true);
            assertCancellationHadNoEffect(before);
        }
    }

    private void assertCancellationHadNoEffect(String before) throws Exception {
        HostsSource kept = database.hostsSourceDao().getById(SECOND_SOURCE_ID).orElseThrow();
        assertEquals(Integer.valueOf(SWITCH_LIST_ID), kept.getFilterListId());
        assertEquals(SWITCH_URL, kept.getFilterListSelectedUrl());
        assertEquals(before, SourceApplyState.fingerprint(database.hostsSourceDao().getAll()));
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry(SECOND_HOST).getType());
        assertKept(SECOND_SOURCE_ID, SECOND_HOST);
        assertEquals(0, sourceModel.syncCount.get());
        assertEquals(0, sourceModel.networkRequests.get());
        assertEquals(0, vpnModel.applyCount.get());
        assertNoSubscriptionWork();
    }

    private List<WorkInfo> work(String name) throws Exception {
        return WorkManager.getInstance(application).getWorkInfosForUniqueWork(name)
                .get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void assertNoSubscriptionWork() throws Exception {
        // Include finished jobs: a fast task is still an unwanted side effect.
        assertTrue("Unexpected source update", work(SourceUpdateService.WORK_NAME_NOW).isEmpty());
        assertTrue("Unexpected bulk subscription", work(FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME).isEmpty());
    }

    private ActivityScenario<HomeActivity> launchSingleFilter() {
        seedDirectoryCache(SWITCH_SUMMARY);
        return ActivityScenario.launch(new Intent(application, HomeActivity.class)
                .putExtra(HomeActivity.EXTRA_NAV_DISCOVER, true));
    }

    private static View removalDialog(HomeActivity activity) {
        String expected = activity.getString(R.string.filterlists_confirm_unsubscribe_message, SWITCH_NAME);
        try {
            for (View root : WindowInspectorCompat.getGlobalWindowViews()) {
                TextView message = root.findViewById(android.R.id.message);
                if (message != null && message.isShown() && expected.contentEquals(message.getText())
                        && root.findViewById(android.R.id.button1) != null) return root;
            }
        } catch (WindowInspectorCompat.ViewRetrievalException e) {
            throw new AssertionError("Could not inspect confirmation window", e);
        }
        return null;
    }

    private static Rect awaitSwitch(ActivityScenario<HomeActivity> scenario, boolean checked) {
        Rect target = new Rect();
        waitForUi(scenario, SWITCH_NAME + " visible switch checked=" + checked, activity -> {
            RecyclerView list = activity.findViewById(R.id.filterlistsRecyclerView);
            if (list == null || list.hasPendingAdapterUpdates() || list.isAnimating()) return false;
            // The unrelated subscribed directory source enables Remove All only after Room
            // delivers membership. Do not accept the switch's initial unchecked default.
            if (!activity.findViewById(R.id.filterlistsRemoveAllButton).isEnabled()) return false;
            RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(0);
            if (holder == null) return false;
            TextView name = holder.itemView.findViewById(R.id.filterlistsItemName);
            MaterialSwitch toggle = holder.itemView.findViewById(R.id.filterlistsItemSwitch);
            if (!SWITCH_NAME.contentEquals(name.getText()) || toggle.isChecked() != checked
                    || !toggle.isShown() || !toggle.isEnabled() || !toggle.getGlobalVisibleRect(target)
                    || activity.findViewById(R.id.filterlistsProgress).getVisibility() != View.GONE) return false;
            int[] origin = new int[2];
            toggle.getRootView().getLocationOnScreen(origin);
            target.offset(origin[0], origin[1]);
            return true;
        });
        return target;
    }

    private static void tapCenter(Rect target) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.centerX(), target.centerY(), 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                assertTrue(InstrumentationRegistry.getInstrumentation().getUiAutomation()
                        .injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
        }
    }

    private static void waitForUi(ActivityScenario<HomeActivity> scenario, String description,
            Predicate<HomeActivity> condition) {
        waitFor(description, () -> {
            AtomicBoolean ready = new AtomicBoolean();
            scenario.onActivity(activity -> ready.set(condition.test(activity)));
            return ready.get();
        });
    }

    private void assertDetachedRemoval(Fragment fragment) throws Exception {
        ActivityScenario<HomeActivity> scenario = mount(fragment);
        try {
            primeVpnCache();
            sourceModel.pauseSync = true;
            scenario.onActivity(activity -> {
                if (fragment instanceof DiscoverCatalogFragment) {
                    removeCatalog((DiscoverCatalogFragment) fragment);
                } else {
                    removeSingle((DiscoverFilterListsFragment) fragment);
                }
            });
            assertTrue("Removal should reach background synchronization",
                    sourceModel.syncEntered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            scenario.close();
            sourceModel.releaseSync.countDown();
            assertRemoved(SOURCE_ID, HOST);
            drainDiskIo();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFalse(fragment.isAdded());
        } finally {
            sourceModel.releaseSync.countDown();
            scenario.close();
        }
    }

    private ActivityScenario<HomeActivity> mount(Fragment fragment) {
        ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class);
        scenario.onActivity(activity -> activity.getSupportFragmentManager().beginTransaction()
                .replace(R.id.nav_fragment_container, fragment).commitNow());
        waitFor("Discover rows", () -> {
            AtomicBoolean ready = new AtomicBoolean();
            scenario.onActivity(activity -> {
                int id = fragment instanceof DiscoverCatalogFragment
                        ? R.id.catalogRecyclerView : R.id.filterlistsRecyclerView;
                RecyclerView recycler = activity.findViewById(id);
                ready.set(recycler != null && recycler.getAdapter() != null
                        && recycler.getAdapter().getItemCount() > 0
                        && recycler.findViewHolderForAdapterPosition(0) != null);
            });
            return ready.get();
        });
        return scenario;
    }

    private void primeVpnCache() throws Exception {
        PreferenceHelper.setAbBlockMethod(application, VPN);
        vpnModel = new RecordingVpnModel(application);
        setApplicationField("adBlockModel", vpnModel);
        assertEquals(BLOCKED, vpnModel.getEntry(HOST).getType());
        assertEquals(BLOCKED, vpnModel.getEntry(SECOND_HOST).getType());
        assertEquals(BLOCKED, vpnModel.getEntry(UNRELATED_HOST).getType());
    }

    private void assertRemoved(int sourceId, String host) {
        waitFor("removed source no longer blocking " + host, () ->
                !database.hostsSourceDao().getById(sourceId).isPresent()
                        && sourceModel.syncCount.get() > 0
                        && vpnModel.getEntry(host).getType() == ALLOWED);
        assertEquals(ALLOWED, database.hostEntryDao().resolveEntry(host).getType());
        assertFalse(database.hostEntryDao().getAll().stream()
                .anyMatch(entry -> host.equals(entry.getHost())));
    }

    private void assertKept(int sourceId, String host) {
        assertTrue(database.hostsSourceDao().getById(sourceId).isPresent());
        assertEquals(BLOCKED, vpnModel.getEntry(host).getType());
    }

    private static void waitForApplyAction(ActivityScenario<HomeActivity> scenario) {
        waitFor("Apply Configuration action", () -> {
            AtomicBoolean visible = new AtomicBoolean();
            scenario.onActivity(activity -> {
                TextView action = activity.findViewById(
                        com.google.android.material.R.id.snackbar_action);
                visible.set(action != null && action.isShown() && activity.getString(
                        R.string.notification_configuration_changed_action)
                        .contentEquals(action.getText()));
            });
            return visible.get();
        });
    }

    private static void removeSingle(DiscoverFilterListsFragment fragment) {
        FilterListsDirectoryApi.ListSummary summary = new FilterListsDirectoryApi.ListSummary(
                LIST_ID, "Removal test", null, new int[]{1}, new int[0], new int[0]);
        invoke(fragment, "updateSubscription",
                new Class<?>[]{FilterListsDirectoryApi.ListSummary.class, boolean.class},
                summary, false);
    }

    private static void removeBulk(DiscoverFilterListsFragment fragment, boolean all) {
        invoke(fragment, "unsubscribeAll", new Class<?>[]{boolean.class}, all);
    }

    private void removeCatalog(DiscoverCatalogFragment fragment) {
        invoke(fragment, "removeExistingSourceByUrl", new Class<?>[]{String.class}, sourceUrl);
    }

    // Invoke the confirmed actions; keep the real executors, database, sync, and UI callbacks.
    private static void invoke(Fragment fragment, String name, Class<?>[] types, Object... args) {
        try {
            Method method = fragment.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            method.invoke(fragment, args);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("Failed to invoke " + name, exception);
        }
    }

    private void seedSource(int id, String url, String host, Integer listId) {
        HostsSource source = new HostsSource();
        source.setId(id);
        source.setLabel("Removal test " + id);
        source.setUrl(url);
        source.setEnabled(true);
        source.setFilterListId(listId);
        if (listId != null) source.setFilterListSelectedUrl(url);
        database.hostsSourceDao().insert(source);
        HostListItem item = new HostListItem();
        item.setHost(host);
        item.setType(BLOCKED);
        item.setKind(RuleKind.EXACT);
        item.setEnabled(true);
        item.setSourceId(id);
        item.setGeneration(database.hostEntryDao().getActiveGeneration());
        database.hostsListItemDao().insert(item);
        database.hostsSourceDao().updateActiveRuleStats(id);
    }

    private void seedDirectoryCache(String summaries) {
        long now = System.currentTimeMillis();
        assertTrue(application.getSharedPreferences("filterlists_cache", Context.MODE_PRIVATE)
                .edit().clear()
                .putString("listsJson", "[" + summaries + "]")
                .putString("syntaxesJson", "[{\"id\":1,\"name\":\"Hosts\"}]")
                .putString("tagsJson", "[]")
                .putString("languagesJson", "[]")
                .putLong("cachedAt", now)
                .putLong("tagsCachedAt", now)
                .commit());
    }

    private void setApplicationField(String name, Object value) throws Exception {
        Field field = AdAwayApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(application, value);
    }

    private static void waitFor(String description, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static void drainDiskIo() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(latch::countDown);
        assertTrue(latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }

    private static final class RecordingSourceModel extends SourceModel {
        final AtomicInteger syncCount = new AtomicInteger();
        final AtomicInteger networkRequests = new AtomicInteger();
        final CountDownLatch syncEntered = new CountDownLatch(1);
        final CountDownLatch releaseSync = new CountDownLatch(1);
        volatile boolean pauseSync;
        private volatile OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            networkRequests.incrementAndGet();
            throw new IOException("Unsubscribe must not require network access");
        }).build();

        RecordingSourceModel(Context context) { super(context); }

        @Override
        public OkHttpClient getHttpClientForUi() { return client; }

        @Override
        public String retrieveHostsSourcesWithReceipt() {
            networkRequests.incrementAndGet();
            return null;
        }

        @Override
        public void syncHostEntries() {
            if (pauseSync) {
                syncEntered.countDown();
                try {
                    assertTrue(releaseSync.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(exception);
                }
            }
            super.syncHostEntries();
            syncCount.incrementAndGet();
        }
    }

    private static final class RecordingVpnModel extends VpnModel {
        final AtomicInteger applyCount = new AtomicInteger();

        RecordingVpnModel(Context context) { super(context); }

        @Override
        public void apply() { applyCount.incrementAndGet(); }
    }

    private final class RecordingRootModel extends AdBlockModel {
        final AtomicInteger applyCount = new AtomicInteger();
        volatile boolean installedRemovedHost;
        volatile boolean installedUnrelatedHost;

        RecordingRootModel(Context context) { super(context); }

        @Override
        public AdBlockMethod getMethod() { return ROOT; }

        @Override
        public void apply() {
            installedRemovedHost = database.hostEntryDao().getAllForRootHostsFile().stream()
                    .anyMatch(entry -> HOST.equals(entry.getHost()));
            installedUnrelatedHost = database.hostEntryDao().getAllForRootHostsFile().stream()
                    .anyMatch(entry -> UNRELATED_HOST.equals(entry.getHost()));
            applyCount.incrementAndGet();
        }

        @Override
        public void revert() { }

        @Override
        public boolean isRecordingLogs() { return false; }

        @Override
        public void setRecordingLogs(boolean recording) { }

        @Override
        public List<String> getLogs() { return Collections.emptyList(); }

        @Override
        public void clearLogs() { }
    }
}
