package org.adaway.ui.hosts;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.inspector.WindowInspector;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.adaway.R;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.discover.DiscoverFragment;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.source.SourceEditActivity;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class SourcesAddSheetLifecycleInstrumentedTest {
    public static class OwnerProbe extends ViewModel {}

    @Test(timeout = 60_000)
    public void standaloneRecreationKeepsRestoredSourcesOwnerAndQueuedWork() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(context, "start standalone recreation");
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        WorkManager scheduler = WorkManager.getInstance(context);
        OneTimeWorkRequest queued = new OneTimeWorkRequest.Builder(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class)
                .setInitialDelay(1, TimeUnit.DAYS).build();
        try (ActivityScenario<HostsSourcesActivity> screen = ActivityScenario.launch(HostsSourcesActivity.class)) {
            scheduler.enqueueUniqueWork(SourceUpdateService.WORK_NAME_NOW, ExistingWorkPolicy.KEEP, queued)
                    .getResult().get(5, TimeUnit.SECONDS);
            AtomicReference<OwnerProbe> before = new AtomicReference<>();
            screen.onActivity(a -> before.set(new ViewModelProvider(
                    a.getSupportFragmentManager().findFragmentById(android.R.id.content)).get(OwnerProbe.class)));
            screen.recreate();
            screen.onActivity(a -> {
                var fragments = a.getSupportFragmentManager();
                fragments.executePendingTransactions();
                Fragment restored = fragments.findFragmentById(android.R.id.content);
                assertTrue(restored instanceof HostsSourcesFragment);
                assertSame("A recreated Sources screen must retain the restored fragment owner",
                        before.get(), new ViewModelProvider(restored).get(OwnerProbe.class));
                assertEquals(1, fragments.getFragments().size());
                assertTrue(a.findViewById(R.id.hosts_sources_add).isShown());
            });
            assertQueued(scheduler, queued);
        } finally {
            scheduler.cancelWorkById(queued.getId()).getResult().get(5, TimeUnit.SECONDS);
            InstrumentedTestState.resetForPassiveRootUi(context, "finish standalone recreation");
        }
    }

    @Test(timeout = 90_000)
    public void browseFromHomeAndStandaloneReusesHomeAndKeepsQueuedRefresh() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        InstrumentedTestState.resetForPassiveRootUi(context, "start browse route");
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        WorkManager scheduler = WorkManager.getInstance(context);
        OneTimeWorkRequest queued = new OneTimeWorkRequest.Builder(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class)
                .setInitialDelay(1, TimeUnit.DAYS).build();
        try (ActivityScenario<HomeActivity> home = ActivityScenario.launch(new Intent(context, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            scheduler.enqueueUniqueWork(SourceUpdateService.WORK_NAME_NOW, ExistingWorkPolicy.KEEP, queued)
                    .getResult().get(5, TimeUnit.SECONDS);
            AtomicReference<HomeActivity> original = new AtomicReference<>();
            home.onActivity(original::set);
            openSheet(home, instrumentation);
            home.onActivity(a -> assertTrue(option(R.id.browseCatalogOption).performClick()));
            assertDiscoverOnOriginal(home, original.get());
            assertQueued(scheduler, queued);

            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                    HostsSourcesActivity.class.getName(), null, false);
            try {
                home.onActivity(a -> a.startActivity(new Intent(a, HostsSourcesActivity.class)));
                Activity standalone = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
                assertNotNull(standalone);
                instrumentation.waitForIdleSync();
                instrumentation.runOnMainSync(() -> assertTrue(
                        standalone.findViewById(R.id.hosts_sources_add).performClick()));
                instrumentation.waitForIdleSync();
                instrumentation.runOnMainSync(() -> assertTrue(option(R.id.browseCatalogOption).performClick()));
                assertDiscoverOnOriginal(home, original.get());
                assertTrue("Browse should clear the intervening standalone screen",
                        standalone.isFinishing() || standalone.isDestroyed());
            } finally {
                instrumentation.removeMonitor(monitor);
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            long end = SystemClock.elapsedRealtime() + 5000;
            boolean[] visibleHome = {true};
            do {
                instrumentation.runOnMainSync(() -> visibleHome[0] =
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                .stream().anyMatch(HomeActivity.class::isInstance));
                if (visibleHome[0]) SystemClock.sleep(25);
            } while (visibleHome[0] && SystemClock.elapsedRealtime() < end);
            assertFalse("Back should leave Discover, not uncover a duplicate Home", visibleHome[0]);
            assertQueued(scheduler, queued);
        } finally {
            scheduler.cancelWorkById(queued.getId()).getResult().get(5, TimeUnit.SECONDS);
            InstrumentedTestState.resetForPassiveRootUi(context, "finish browse route");
        }
    }

    private static void assertDiscoverOnOriginal(ActivityScenario<HomeActivity> home, HomeActivity expected) {
        long end = SystemClock.elapsedRealtime() + 5000;
        boolean[] visible = {false};
        do {
            home.onActivity(a -> {
                assertSame("Browse must reuse the original Home task", expected, a);
                Fragment tab = a.getSupportFragmentManager().findFragmentById(R.id.nav_fragment_container);
                visible[0] = a.hasWindowFocus() && tab instanceof DiscoverFragment && tab.isResumed();
            });
            if (!visible[0]) SystemClock.sleep(25);
        } while (!visible[0] && SystemClock.elapsedRealtime() < end);
        assertTrue("Discover must be the active destination", visible[0]);
    }

    private static void assertQueued(WorkManager scheduler, OneTimeWorkRequest queued) throws Exception {
        var jobs = scheduler.getWorkInfosForUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                .get(5, TimeUnit.SECONDS).stream().filter(job -> !job.getState().isFinished())
                .collect(Collectors.toList());
        assertEquals(1, jobs.size());
        assertEquals(queued.getId(), jobs.get(0).getId());
        assertEquals(WorkInfo.State.ENQUEUED, jobs.get(0).getState());
    }

    @Test(timeout = 90_000)
    public void detachedSheetIgnoresLateTapsAndFreshSheetOpensEditor() {
        Context context = ApplicationProvider.getApplicationContext();
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        InstrumentedTestState.resetForPassiveRootUi(context, "start add sheet lifecycle");
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            openSheet(scenario, instrumentation);
            AtomicReference<RuntimeException> lateTapError = new AtomicReference<>();
            Instrumentation.ActivityMonitor editor = instrumentation.addMonitor(
                    SourceEditActivity.class.getName(), null, false);
            Instrumentation.ActivityMonitor catalog = instrumentation.addMonitor(
                    HomeActivity.class.getName(), null, false);
            try {
                scenario.onActivity(home -> {
                    View custom = option(R.id.addCustomOption);
                    View browse = option(R.id.browseCatalogOption);
                    Fragment tab = home.getSupportFragmentManager()
                            .findFragmentById(R.id.nav_fragment_container);
                    Fragment owner = tab.getChildFragmentManager()
                            .findFragmentById(R.id.hosts_sources_child_container);
                    assertNotNull(owner);
                    home.navigateTo(R.id.nav_more);
                    home.getSupportFragmentManager().executePendingTransactions();
                    assertFalse("Exercise a detached owner", owner.isAdded());
                    // Replay clicks retained by the window before its owner was replaced.
                    try {
                        custom.performClick();
                        browse.performClick();
                    } catch (RuntimeException exception) {
                        lateTapError.set(exception);
                    }
                    if (lateTapError.get() == null) {
                        assertFalse("Obsolete dialog still attached", custom.isAttachedToWindow());
                    }
                });
                if (lateTapError.get() != null) {
                    throw new AssertionError("Detached add sheet dispatched a stale tap", lateTapError.get());
                }
                instrumentation.waitForIdleSync();
                assertEquals(0, editor.getHits());
                assertEquals(0, catalog.getHits());

                openSheet(scenario, instrumentation);
                scenario.onActivity(home -> assertTrue(option(R.id.addCustomOption).performClick()));
                Activity opened = instrumentation.waitForMonitorWithTimeout(editor, 10_000);
                assertNotNull("Current sheet must still open the custom editor", opened);
                instrumentation.runOnMainSync(opened::finish);
            } finally {
                instrumentation.removeMonitor(editor);
                instrumentation.removeMonitor(catalog);
            }
        } finally {
            InstrumentedTestState.resetForPassiveRootUi(context, "finish add sheet lifecycle");
        }
    }

    private static void openSheet(ActivityScenario<HomeActivity> scenario, Instrumentation instrumentation) {
        scenario.onActivity(home -> home.navigateTo(R.id.nav_sources));
        instrumentation.waitForIdleSync();
        scenario.onActivity(home -> assertTrue(home.findViewById(R.id.hosts_sources_add).performClick()));
        instrumentation.waitForIdleSync();
    }

    private static View option(int id) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            View option = root.findViewById(id);
            if (option != null && option.isShown()) return option;
        }
        throw new AssertionError("Missing visible add-sheet option: " + id);
    }
}
