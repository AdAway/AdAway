package org.adaway.ui.home;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;

import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.testing.VisibleTextAction;
import org.adaway.ui.hosts.HostsSourcesViewModel;
import org.adaway.ui.prefs.PrefsActivity;
import org.adaway.ui.prefs.PrefsUpdateFragment;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.android.material.appbar.MaterialToolbar;

import java.io.IOException;
import java.lang.reflect.Field;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

@RunWith(AndroidJUnit4.class)
public class HostsStartupCheckInstrumentedTest {
    private static final String URL = "https://startup-fixture.invalid/hosts";
    private static final ZonedDateTime OLD = ZonedDateTime.parse("2020-01-01T00:00:00Z");
    private final AtomicInteger heads = new AtomicInteger();
    private final AtomicInteger otherRequests = new AtomicInteger();
    private final List<String> requestedUrls = new CopyOnWriteArrayList<>();
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private boolean holdFirst;
    private final List<HostsSource> inserted = new ArrayList<>();
    private AdAwayApplication app;
    private HostsSourceDao dao;
    private List<HostsSource> previouslyEnabled;
    private Object oldHead, oldBody, oldBlock;
    private Field processGate;
    private Object previousAttempt;
    private CountingProtection protection;

    @Before public void setUp() throws Exception {
        app = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(app, "startup fixture");
        PreferenceHelper.setAbBlockMethod(app, AdBlockMethod.VPN);
        processGate = HomeActivity.class.getDeclaredField("hostsStartupCheck");
        processGate.setAccessible(true);
        previousAttempt = processGate.get(null);
        processGate.set(null, null);
        dao = AppDatabase.getInstance(app).hostsSourceDao();
        previouslyEnabled = dao.getEnabled();
        for (HostsSource s : previouslyEnabled) dao.setSourceEnabled(s.getId(), false);
        seed(URL);
        OkHttpClient local = new OkHttpClient.Builder().addInterceptor(chain -> {
            String modified = "Thu, 02 Jan 2020 00:00:00 GMT";
            if (chain.request().method().equals("HEAD")
                    && chain.request().url().host().equals("startup-fixture.invalid")) {
                requestedUrls.add(chain.request().url().toString());
                int number = heads.incrementAndGet();
                if (holdFirst && number == 1) {
                    entered.countDown();
                    try {
                        if (!release.await(45, TimeUnit.SECONDS)) throw new IOException("fixture timeout");
                    } catch (InterruptedException e) {
                        throw new IOException(e);
                    }
                } else if (holdFirst) {
                    modified = "Fri, 03 Jan 2020 00:00:00 GMT";
                }
            } else {
                otherRequests.incrementAndGet();
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").header("Last-Modified", modified)
                    .body(ResponseBody.create(null, chain.request().method().equals("GET")
                            ? "0.0.0.0 banner-fixture.example\n" : "")).build();
        }).build();
        oldHead = swap(SourceModel.class, app.getSourceModel(), "cachedHeadClient", local);
        oldBody = swap(SourceModel.class, app.getSourceModel(), "cachedHttpClient", local);
        protection = new CountingProtection(app);
        oldBlock = swap(AdAwayApplication.class, app, "adBlockModel", protection);
    }

    @After public void tearDown() throws Exception {
        release.countDown();
        awaitIdle();
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(app.getSourceModel()::dismissMetadataCheck);
        swap(SourceModel.class, app.getSourceModel(), "cachedHeadClient", oldHead);
        swap(SourceModel.class, app.getSourceModel(), "cachedHttpClient", oldBody);
        swap(AdAwayApplication.class, app, "adBlockModel", oldBlock);
        for (HostsSource s : inserted) dao.delete(s);
        for (HostsSource s : previouslyEnabled) dao.setSourceEnabled(s.getId(), true);
        processGate.set(null, previousAttempt);
        InstrumentedTestState.resetForPassiveRootUi(app, "startup fixture cleanup");
    }

    @Test public void enabledLauncherChecksMetadataOnceAndRecreationDoesNotDownloadOrApply() {
        toggleHostsPreference();
        assertTrue(PreferenceHelper.getUpdateCheck(app));
        assertFalse(PreferenceHelper.getUpdateCheckAppStartup(app));
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            awaitIdle();
            assertEquals("enabled startup must probe metadata", 1, heads.get());
            assertTrue(dao.getByUrl(URL).orElseThrow().hasNewerOnlineCopy());
            assertEquals(OLD.toInstant(), dao.getByUrl(URL).orElseThrow()
                    .getLocalModificationDate().toInstant());
            assertHomeCount(home, 1);
            home.recreate();
        }
        try (ActivityScenario<HomeActivity> ignored = ActivityScenario.launch(launcher())) {
            awaitIdle();
            assertEquals(1, heads.get());
            assertNoImport();
        }
    }

    @Test public void disabledHostsPreferenceLeavesMetadataUntouched() {
        toggleHostsPreference();
        toggleHostsPreference();
        assertFalse(PreferenceHelper.getUpdateCheck(app));
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.recreate();
            assertSkipped();
        }
    }

    @Test public void passiveHomeEntryAndBusyLauncherDoNotDeferAProbe() throws Exception {
        toggleHostsPreference();
        try (ActivityScenario<HomeActivity> ignored = ActivityScenario.launch(new Intent(app, HomeActivity.class)
                .setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            assertSkipped();
        }
        try (SourceOperationCoordinator.Lease lease = app.getSourceOperations().acquire();
                ActivityScenario<HomeActivity> ignored = ActivityScenario.launch(launcher())) {
            assertEquals(0, heads.get());
        }
        assertSkipped();
    }

    @Test public void nineSourcesRotateAcrossLaunchesAndHomeShowsFreshness() throws Exception {
        for (int i = 0; i < 8; i++) seed(URL + i);
        toggleHostsPreference(true);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            awaitIdle();
            assertEquals(8, heads.get());
            for (int i = 0; i < 8; i++) assertEquals(inserted.get(i).getUrl(), requestedUrls.get(i));
            assertFalse(dao.getByUrl(URL + 7).orElseThrow().hasNewerOnlineCopy());
            assertHomeCount(home, 8);
            home.recreate();
            awaitIdle();
            assertEquals(8, heads.get());
        }
        processGate.set(null, null); // Simulate only the process reset; keep real preferences and Room.
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            awaitIdle();
            assertEquals(9, heads.get());
            assertEquals(URL + 7, requestedUrls.get(8));
            assertHomeCount(home, 9);
            assertNoImport();
        }
        processGate.set(null, null);
        try (ActivityScenario<HomeActivity> ignored = ActivityScenario.launch(launcher())) {
            awaitIdle();
            assertEquals(17, heads.get());
            assertEquals(requestedUrls.subList(0, 8), requestedUrls.subList(9, 17));
            assertNoImport();
        }
    }

    @Test public void slowStartupDoesNotBlockManualCheckOrOverwriteItsNewerResult() throws Exception {
        for (int i = 0; i < 8; i++) seed(URL + i);
        holdFirst = true;
        toggleHostsPreference();
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            String menu = "not attempted";
            try {
                assertTrue("startup HEAD reached fixture", entered.await(10, TimeUnit.SECONDS));
                try (var lease = app.getSourceOperations().tryAcquire()) {
                    assertNotNull("manual operation must not wait for startup", lease);
                    assertTrue(app.getSourceModel().runSourceMutation(() -> true));
                }
                home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
                menu = "selecting Check updates; manual state before=" + manualCheckState();
                clickSourcesCheck(home);
                menu += "; row click returned; manual state after=" + manualCheckState();
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (!dao.getByUrl(URL + 7).orElseThrow(
                        () -> new AssertionError("Missing fixture " + URL + 7)).hasNewerOnlineCopy()
                        && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20);
                for (HostsSource s : inserted) {
                    ZonedDateTime online = dao.getByUrl(s.getUrl()).orElseThrow(
                            () -> new AssertionError("Missing fixture " + s.getUrl())).getOnlineModificationDate();
                    assertEquals("manual check timestamp for " + s.getUrl() + " before releasing startup HEAD",
                            OLD.plusDays(2).toInstant(), online == null ? null : online.toInstant());
                }
            } catch (AssertionError failure) {
                throw new AssertionError(failure.getMessage() + "; " + heldStartupDiagnostics(menu), failure);
            } finally {
                release.countDown();
            }
            awaitIdle();
            assertEquals("one held startup HEAD plus all nine manual HEADs", 10, heads.get());
            assertEquals(OLD.plusDays(2).toInstant(),
                    dao.getByUrl(URL).orElseThrow().getOnlineModificationDate().toInstant());
            home.onActivity(a -> a.findViewById(R.id.nav_home).performClick());
            assertHomeCount(home, 9);
            assertNoImport();
        }
    }

    private String manualCheckState() {
        Integer message = app.getSourceModel().getMetadataCheckMessage().getValue();
        return message == null ? "none" : app.getResources().getResourceEntryName(message);
    }

    private String heldStartupDiagnostics(String menu) {
        var state = app.getSourceModel().getState().getValue();
        String operations = "menu=" + menu + "; manual state now=" + manualCheckState()
                + "; source state=" + (state == null ? "none" : state.resolve(app))
                + "; source operation busy=" + app.getSourceOperations().isBusy()
                + "; HEADs=" + heads.get() + " (first 10: "
                + requestedUrls.stream().limit(10).collect(Collectors.joining(", ")) + ")"
                + "; unrelated requests=" + otherRequests.get() + "; applies=" + protection.applies.get();
        StringBuilder snapshot = new StringBuilder(operations);
        for (HostsSource fixture : inserted) {
            snapshot.append("\n").append(fixture.getUrl()).append(": ").append(dao.getByUrl(fixture.getUrl())
                    .map(row -> "enabled=" + row.isEnabled() + ", local=" + row.getLocalModificationDate()
                            + ", online=" + row.getOnlineModificationDate()).orElse("missing"));
        }
        return snapshot.toString();
    }

    @Test public void offlineSourcesCheckExplainsFailureAndRetryUsesRestoredConnection() throws Exception {
        SourceModel online = app.getSourceModel();
        AtomicBoolean disconnected = new AtomicBoolean(true);
        installSwitchableConnection(disconnected);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.error_no_connection_message);
            home.recreate();
            assertSourceMessage(home, R.string.error_no_connection_message);
            UiEvidence.capture(app, "offline-source-check-after-rotation");
            assertEquals(0, heads.get());
            disconnected.set(false);
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.status_update_available);
            UiEvidence.capture(app, "source-check-success-after-retry");
            assertEquals(1, heads.get());
            assertTrue(dao.getByUrl(URL).orElseThrow().hasNewerOnlineCopy());
            assertNoImport();
            home.onActivity(a -> {
                View dismiss = a.findViewById(R.id.dismiss_source_metadata_check);
                assertTrue(dismiss.isShown());
                assertTrue(dismiss.performClick());
                assertFalse(a.findViewById(R.id.source_metadata_check_status).isShown());
            });
            home.recreate();
            home.onActivity(a -> assertFalse(a.findViewById(R.id.source_metadata_check_status).isShown()));
        } finally {
            swap(AdAwayApplication.class, app, "sourceModel", online);
        }
    }

    private void installSwitchableConnection(AtomicBoolean disconnected) throws Exception {
        SourceModel model = new SourceModel(new ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                return CONNECTIVITY_SERVICE.equals(name) && disconnected.get()
                        ? null : super.getSystemService(name);
            }
        });
        OkHttpClient client = app.getSourceModel().getHttpClientForUi();
        swap(SourceModel.class, model, "cachedHeadClient", client);
        swap(SourceModel.class, model, "cachedHttpClient", client);
        swap(AdAwayApplication.class, app, "sourceModel", model);
    }

    @Test public void fullRetrievalRetiresOfflineBannerButNotPendingProtection() throws Exception {
        SourceModel online = app.getSourceModel();
        AtomicBoolean disconnected = new AtomicBoolean(true);
        installSwitchableConnection(disconnected);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.error_no_connection_message);
            clickSourcesAction(home, R.string.menu_update_all);
            assertSourceMessage(home, R.string.notification_configuration_failed);
            assertSourceMessage(home, R.string.error_no_connection_message);
            assertEquals(0, otherRequests.get());
            UiEvidence.capture(app, "full-retrieval-offline-failure-keeps-check");

            disconnected.set(false);
            clickSourcesAction(home, R.string.menu_update_all);
            assertSourceMessage(home, R.string.notification_configuration_changed);
            assertEquals(1, protection.applies.get());
            assertEquals(1, otherRequests.get());
            assertEquals(1, dao.getByUrl(URL).orElseThrow().getSize());
            home.onActivity(a -> assertFalse("Successful full retrieval must retire the offline check",
                    a.findViewById(R.id.source_metadata_check_status).isShown()));
            UiEvidence.capture(app, "full-retrieval-success-retires-offline-check");
            home.recreate();
            assertSourceMessage(home, R.string.notification_configuration_changed);
            home.onActivity(a -> assertFalse(a.findViewById(R.id.source_metadata_check_status).isShown()));
            UiEvidence.capture(app, "full-retrieval-recreated-pending-protection");
        } finally {
            swap(AdAwayApplication.class, app, "sourceModel", online);
        }
    }

    @Test public void successfulFileOnlyRetrievalKeepsOfflineBanner() throws Exception {
        SourceModel online = app.getSourceModel();
        installSwitchableConnection(new AtomicBoolean(true));
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.error_no_connection_message);
            dao.setSourceEnabled(inserted.get(0).getId(), false);
            String file = "content://org.adaway.test.hosts/success.txt";
            HostsSource local = new HostsSource();
            local.setLabel("Offline file");
            local.setUrl(file);
            local.setEnabled(true);
            dao.insert(local);
            inserted.add(dao.getByUrl(file).orElseThrow());

            clickSourcesAction(home, R.string.menu_update_all);
            // Editing the enabled selection already shows the same pending-change message.
            // Wait for the imported file itself, not that preexisting snackbar.
            long deadline = SystemClock.elapsedRealtime() + 10000;
            while ((dao.getByUrl(file).orElseThrow().getSize() != 2 || protection.applies.get() != 1)
                    && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(25);
            }
            assertSourceMessage(home, R.string.notification_configuration_changed);
            assertEquals(2, dao.getByUrl(file).orElseThrow().getSize());
            assertEquals(1, protection.applies.get());
            assertNotNull(AppDatabase.getInstance(app).hostEntryDao().getEntry("fresh-success.example"));
            assertNotNull(AppDatabase.getInstance(app).hostEntryDao().getEntry("second-success.example"));
            assertEquals(0, otherRequests.get());
            assertSourceMessage(home, R.string.error_no_connection_message);
            home.recreate();
            assertSourceMessage(home, R.string.error_no_connection_message);
            UiEvidence.capture(app, "file-only-retrieval-keeps-offline-check");
        } finally {
            awaitIdle();
            swap(AdAwayApplication.class, app, "sourceModel", online);
        }
    }

    @Test public void failedNetworkRetrievalKeepsOfflineBanner() throws Exception {
        SourceModel online = app.getSourceModel();
        AtomicBoolean disconnected = new AtomicBoolean(true);
        installSwitchableConnection(disconnected);
        OkHttpClient failing = new OkHttpClient.Builder().addInterceptor(chain -> {
            otherRequests.incrementAndGet();
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(503).message("Unavailable").body(ResponseBody.create(null, "")).build();
        }).build();
        swap(SourceModel.class, app.getSourceModel(), "cachedHttpClient", failing);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.error_no_connection_message);
            disconnected.set(false);

            clickSourcesAction(home, R.string.menu_update_all);
            assertSourceMessage(home, R.string.notification_configuration_failed);
            assertTrue("Full retrieval must attempt the network", otherRequests.get() > 0);
            assertEquals(0, protection.applies.get());
            assertSourceMessage(home, R.string.error_no_connection_message);
        } finally {
            awaitIdle();
            swap(AdAwayApplication.class, app, "sourceModel", online);
        }
    }

    @Test public void cancelledNetworkRetrievalKeepsOfflineBanner() throws Exception {
        SourceModel online = app.getSourceModel();
        AtomicBoolean disconnected = new AtomicBoolean(true);
        installSwitchableConnection(disconnected);
        CountDownLatch requested = new CountDownLatch(1), respond = new CountDownLatch(1);
        OkHttpClient held = new OkHttpClient.Builder().addInterceptor(chain -> {
            otherRequests.incrementAndGet();
            requested.countDown();
            try {
                if (!respond.await(15, TimeUnit.SECONDS)) throw new IOException("Held retrieval timed out");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException(error);
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture")
                    .body(ResponseBody.create(null, "0.0.0.0 cancelled-fixture.example\n")).build();
        }).build();
        swap(SourceModel.class, app.getSourceModel(), "cachedHttpClient", held);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            clickSourcesCheck(home);
            assertSourceMessage(home, R.string.error_no_connection_message);
            disconnected.set(false);

            clickSourcesAction(home, R.string.menu_update_all);
            assertTrue("Full retrieval must reach held network response", requested.await(10, TimeUnit.SECONDS));
            app.getSourceModel().requestStop();
            respond.countDown();
            awaitIdle();
            assertEquals(0, protection.applies.get());
            assertEquals(17, dao.getByUrl(URL).orElseThrow().getSize());
            assertSourceMessage(home, R.string.error_no_connection_message);
        } finally {
            respond.countDown();
            awaitIdle();
            swap(AdAwayApplication.class, app, "sourceModel", online);
        }
    }

    @Test public void repeatedMenuCheckWhileWaitingStartsOnlyOneRequest() throws Exception {
        holdFirst = true;
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            try {
                clickSourcesCheck(home);
                assertTrue("Manual check must reach the test source", entered.await(10, TimeUnit.SECONDS));
                assertSourceMessage(home, R.string.status_check);
                clickSourcesCheck(home);
                // Keep the first request held through dispatch of the second menu action.
                AtomicBoolean closed = new AtomicBoolean();
                long deadline = SystemClock.elapsedRealtime() + 5000;
                do {
                    home.onActivity(a -> closed.set(!((MaterialToolbar) a.findViewById(
                            R.id.hosts_sources_toolbar)).isOverflowMenuShowing()));
                    if (!closed.get()) SystemClock.sleep(25);
                } while (!closed.get() && SystemClock.elapsedRealtime() < deadline);
                assertTrue("Second menu action must finish dispatch before releasing HEAD", closed.get());
                assertSourceMessage(home, R.string.status_check);
            } finally {
                release.countDown();
            }
            assertSourceMessage(home, R.string.status_update_available);
            assertEquals(1, heads.get());
            assertNoImport();
        }
    }

    @Test public void closingAndReopeningActivityJoinsPendingManualCheck() throws Exception {
        holdFirst = true;
        AtomicReference<HostsSourcesViewModel> originalViewModel = new AtomicReference<>();
        try {
            try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
                home.onActivity(a -> {
                    a.findViewById(R.id.nav_sources).performClick();
                    originalViewModel.set(new ViewModelProvider(a).get(HostsSourcesViewModel.class));
                });
                clickSourcesCheck(home);
                assertTrue("Manual check must reach the test source", entered.await(10, TimeUnit.SECONDS));
                assertSourceMessage(home, R.string.status_check);
            }
            try (ActivityScenario<HomeActivity> reopened = ActivityScenario.launch(launcher())) {
                reopened.onActivity(a -> {
                    a.findViewById(R.id.nav_sources).performClick();
                    assertNotSame(originalViewModel.get(), new ViewModelProvider(a)
                            .get(HostsSourcesViewModel.class));
                });
                assertSourceMessage(reopened, R.string.status_check);
                clickSourcesCheck(reopened);
                assertSourceMessage(reopened, R.string.status_check);
                release.countDown();
                assertSourceMessage(reopened, R.string.status_update_available);
                assertEquals(1, heads.get());
                assertNoImport();
            }
            try (ActivityScenario<HomeActivity> completed = ActivityScenario.launch(launcher())) {
                completed.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
                assertSourceMessage(completed, R.string.status_update_available);
                assertEquals(1, heads.get());
            }
        } finally {
            release.countDown();
        }
    }

    @Test public void unchangedListFinishesWhileAwayWithoutImportingOrLosingResult() throws Exception {
        holdFirst = true;
        ZonedDateTime current = OLD.plusDays(1);
        dao.updateModificationDates(inserted.get(0).getId(), current, OLD);
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(launcher())) {
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            try {
                clickSourcesCheck(home);
                assertTrue("Manual check reached the source", entered.await(10, TimeUnit.SECONDS));
                home.onActivity(a -> a.findViewById(R.id.nav_home).performClick());
                assertHomeCount(home, 0);
            } finally {
                release.countDown();
            }
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (!current.toInstant().equals(dao.getByUrl(URL).orElseThrow()
                    .getOnlineModificationDate().toInstant()) && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(25);
            }
            assertEquals("Check must publish the observed date while Home is displayed",
                    current.toInstant(), dao.getByUrl(URL).orElseThrow().getOnlineModificationDate().toInstant());
            home.onActivity(a -> a.findViewById(R.id.nav_sources).performClick());
            assertSourceMessage(home, R.string.status_no_update_found);
            HostsSource saved = dao.getByUrl(URL).orElseThrow();
            assertEquals(current.toInstant(), saved.getLocalModificationDate().toInstant());
            assertFalse(saved.hasNewerOnlineCopy());
            assertEquals(1, heads.get());
            assertEquals(0, otherRequests.get());
            assertEquals(0, protection.applies.get());
        }
    }

    private void clickSourcesCheck(ActivityScenario<HomeActivity> home) {
        clickSourcesAction(home, R.string.menu_check_updates);
    }

    private void clickSourcesAction(ActivityScenario<HomeActivity> home, int actionLabel) {
        // Connect accessibility before opening the popup; attaching can change the focused window.
        InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AtomicBoolean opened = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            home.onActivity(a -> {
                MaterialToolbar bar = a.findViewById(R.id.hosts_sources_toolbar);
                var tab = a.getSupportFragmentManager().findFragmentById(R.id.nav_fragment_container);
                var child = tab == null ? null : tab.getChildFragmentManager()
                        .findFragmentById(R.id.hosts_sources_child_container);
                if (child != null && child.isResumed() && bar != null && bar.isShown()
                        && bar.hasWindowFocus() && bar.isLaidOut()
                        && bar.getMenu().findItem(R.id.action_hosts_check_updates) != null) {
                    opened.set(bar.showOverflowMenu());
                }
            });
            if (!opened.get()) SystemClock.sleep(25);
        } while (!opened.get() && SystemClock.elapsedRealtime() < deadline);
        assertTrue("Sources did not open its overflow menu", opened.get());
        String label = app.getString(actionLabel);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            VisibleTextAction.click(label);
            return;
        }
        AtomicBoolean selected = new AtomicBoolean();
        AtomicReference<String> window = new AtomicReference<>("none");
        deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            home.onActivity(a -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    if (!root.hasWindowFocus()) continue;
                    window.set(root.getClass().getSimpleName());
                    if (root == a.getWindow().getDecorView()) continue;
                    ArrayList<View> matches = new ArrayList<>();
                    root.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                    for (View match : matches) {
                        Rect bounds = new Rect();
                        if (!(match instanceof TextView text) || !label.contentEquals(text.getText())
                                || !match.isShown() || !match.getGlobalVisibleRect(bounds)) continue;
                        View row = match;
                        while (row.getParent() instanceof View parent) {
                            if (parent instanceof ListView list) {
                                int position = list.getPositionForView(row);
                                if (position >= 0 && list.getAdapter().isEnabled(position)) {
                                    selected.set(list.performItemClick(row, position,
                                            list.getItemIdAtPosition(position)));
                                }
                                return;
                            }
                            row = parent;
                        }
                    }
                }
            });
            if (!selected.get()) SystemClock.sleep(25);
        } while (!selected.get() && SystemClock.elapsedRealtime() < deadline);
        assertTrue("Missing enabled " + label + " row; focused window=" + window.get(), selected.get());
    }

    private void assertSourceMessage(ActivityScenario<HomeActivity> home, int message) {
        String expected = app.getString(message);
        AtomicBoolean visible = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            home.onActivity(a -> {
                ArrayList<View> views = new ArrayList<>();
                a.findViewById(R.id.coordinator).findViewsWithText(views, expected, View.FIND_VIEWS_WITH_TEXT);
                visible.set(views.stream().anyMatch(v -> v instanceof TextView text
                        && v.isShown() && expected.contentEquals(text.getText())));
            });
            if (!visible.get()) SystemClock.sleep(25);
        } while (!visible.get() && SystemClock.elapsedRealtime() < deadline);
        assertTrue("Expected check result on Sources: " + expected, visible.get());
    }

    private void assertHomeCount(ActivityScenario<HomeActivity> home, int n) {
        String expected = app.getResources().getQuantityString(R.plurals.outdated_source_label, n, n);
        AtomicBoolean visible = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            home.onActivity(a -> {
                TextView count = a.findViewById(R.id.outdatedSourcesTextView);
                visible.set(count != null && count.isShown() && expected.contentEquals(count.getText()));
            });
            if (!visible.get()) SystemClock.sleep(25);
        } while (!visible.get() && SystemClock.elapsedRealtime() < deadline);
        assertTrue("Home must show " + expected, visible.get());
    }

    private Intent launcher() {
        return Intent.makeMainActivity(new android.content.ComponentName(app, HomeActivity.class));
    }

    private void toggleHostsPreference() {
        toggleHostsPreference(false);
    }

    private void toggleHostsPreference(boolean verifyPresentedSummary) {
        try (ActivityScenario<PrefsActivity> settings = ActivityScenario.launch(PrefsActivity.class)) {
            settings.onActivity(a -> {
                PrefsUpdateFragment f = new PrefsUpdateFragment();
                a.getSupportFragmentManager().beginTransaction().replace(android.R.id.content, f).commitNow();
                f.findPreference(app.getString(R.string.pref_update_check_key)).performClick();
                if (verifyPresentedSummary) f.scrollToPreference(app.getString(R.string.pref_update_check_key));
            });
            if (verifyPresentedSummary) assertVisibleSummary();
        }
    }

    private void assertVisibleSummary() {
        String expected = app.getString(R.string.pref_update_check_summary);
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            var root = InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (var node : root.findAccessibilityNodeInfosByText(expected)) {
                    if (node.isVisibleToUser() && node.getText() != null
                            && expected.contentEquals(node.getText())) return;
                }
            }
            SystemClock.sleep(30);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Expected visible summary: " + expected);
    }

    private void seed(String url) {
        assertFalse(dao.getByUrl(url).isPresent());
        HostsSource s = new HostsSource();
        s.setLabel("Startup check"); s.setUrl(url); s.setEnabled(true);
        s.setLocalModificationDate(OLD); s.setOnlineModificationDate(OLD); s.setSize(17);
        dao.insert(s);
        inserted.add(dao.getByUrl(url).orElseThrow());
    }

    private void assertSkipped() {
        awaitIdle();
        assertEquals(0, heads.get());
        assertFalse(dao.getByUrl(URL).orElseThrow().hasNewerOnlineCopy());
        assertNoImport();
    }

    private void assertNoImport() {
        assertEquals("No body or unrelated requests", 0, otherRequests.get());
        assertEquals(0, protection.applies.get());
        for (HostsSource s : inserted) {
            HostsSource saved = dao.getByUrl(s.getUrl()).orElseThrow();
            assertEquals(17, saved.getSize());
            assertEquals(OLD.toInstant(), saved.getLocalModificationDate().toInstant());
        }
    }

    private void awaitIdle() {
        try {
            CompletableFuture<?> check = (CompletableFuture<?>) processGate.get(null);
            if (check != null) check.get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("startup check did not finish", e);
        }
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (app.getSourceOperations().isBusy() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(10);
        }
        assertFalse("Startup work must release the source operation", app.getSourceOperations().isBusy());
        deadline = SystemClock.elapsedRealtime() + 10000;
        while (Integer.valueOf(R.string.status_check).equals(
                app.getSourceModel().getMetadataCheckMessage().getValue())
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(10);
        }
        assertNotEquals("Manual check must finish before fixture cleanup",
                Integer.valueOf(R.string.status_check),
                app.getSourceModel().getMetadataCheckMessage().getValue());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static Object swap(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        Object old = f.get(target);
        f.set(target, value);
        return old;
    }

    private static final class CountingProtection extends AdBlockModel {
        final AtomicInteger applies = new AtomicInteger();
        CountingProtection(Context c) { super(c); applied.postValue(false); }
        @Override public AdBlockMethod getMethod() { return AdBlockMethod.VPN; }
        @Override public void apply() { applies.incrementAndGet(); }
        @Override public void revert() { }
        @Override public boolean isRecordingLogs() { return false; }
        @Override public void setRecordingLogs(boolean value) { }
        @Override public List<String> getLogs() { return Collections.emptyList(); }
        @Override public void clearLogs() { }
    }
}
