package org.adaway.ui.hosts;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.OUTPUT_CANCELLED;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.OUTPUT_REVIEW_COUNT;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.OUTPUT_REVIEW_PREVIEW;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.OUTPUT_SKIPPED_NO_URL;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.OUTPUT_SKIPPED_UNSUPPORTED;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.PROGRESS_CURRENT_ID;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.PROGRESS_CURRENT_NAME;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.PROGRESS_DONE;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.PROGRESS_TOTAL;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.RESULT_NOTIFICATION_TAG;
import static org.adaway.ui.hosts.FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.work.BackoffPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.helper.NotificationHelper;
import org.adaway.model.source.FilterListsDirectoryApi;
import org.adaway.testing.DiscoverDirectoryFixture;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.testing.VisibleTextAction;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker.Dependencies;
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker.DirectoryClient;
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker.SubscribeAllRecorder;
import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * N-06 / WF:DISC-055. One bulkNotificationCase per invocation on a disposable, unlocked
 * AOSP test profile with an unobstructed shade. Only "blocked" needs app or channel alerts off.
 * No test posts a copy of a notification or sends a PendingIntent on behalf of System UI.
 */
@RunWith(AndroidJUnit4.class)
public class FilterListsNotificationNavigationInstrumentedTest {
    private static final int ID = 42;
    private static final int GROUP_FIXTURES = 8;
    private static final String CHANNEL = NotificationHelper.FILTERLISTS_NOTIFICATION_CHANNEL;
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String FIRST_NAME = "Regional Browser Unsupported";
    private static final String PREPARING = "Preparing\u2026";
    private static final String BULLET = " \u2022 ";
    private static final String COUNT = "1/2 (50%)";
    private static final String DONE = "Added 0 | Already 0 | No URL 1 | Unsupported 1";
    private static final String ERROR = "Network error. Will retry.";

    private Context context;
    private NotificationManager notifications;
    private WorkManager wm;
    private String mode;
    private UUID id;
    private HomeActivity original;
    private int originalTask;
    private int addedAccessFlags;
    private boolean requestedShade;
    private boolean requireGroupedShade;
    private final CountDownLatch lists = new CountDownLatch(1);
    private final CountDownLatch directoryEntered = new CountDownLatch(1);
    private final CountDownLatch detail = new CountDownLatch(1);

    @Test(timeout = 180_000)
    public void postedNotificationToMatchingSubscription() throws Exception {
        mode = InstrumentationRegistry.getArguments().getString("bulkNotificationCase", "");
        assumeTrue("Opt in on a disposable device with bulkNotificationCase", !mode.isEmpty());
        requireGroupedShade = "true".equals(InstrumentationRegistry.getArguments().getString("groupedShade"));
        assertTrue("Grouped fixture requires the completed case", !requireGroupedShade || is("completed"));
        assertTrue("Unknown bulkNotificationCase: " + mode, Arrays.asList("foreground",
                "background", "newTask", "completed", "cancel", "retry", "blocked",
                "cancelDirectoryError").contains(mode));
        context = ApplicationProvider.getApplicationContext();
        notifications = context.getSystemService(NotificationManager.class);
        NotificationHelper.createNotificationChannels(context);
        NotificationChannel channel = notifications.getNotificationChannel(CHANNEL);
        assertNotNull(channel);
        assertEquals("Configure app notifications and FilterListsChannel before running " + mode,
                !is("blocked"), notifications.areNotificationsEnabled()
                        && channel.getImportance() != NotificationManager.IMPORTANCE_NONE);

        InstrumentedTestState.resetForPassiveRootUi(context, "notification navigation");
        org.adaway.helper.PreferenceHelper.setAbBlockMethod(context,
                org.adaway.model.adblocking.AdBlockMethod.VPN);
        wm = WorkManager.getInstance(context);
        DiscoverDirectoryFixture.seed(context);
        clearPosts();
        await("old progress and result cleared", () -> posted(null) == null && posted(RESULT_NOTIFICATION_TAG) == null);
        FilterListsSubscribeAllWorker.setDependenciesForTest(new Fixture());
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> {
                original = activity;
                originalTask = activity.getTaskId();
                activity.findViewById(R.id.nav_discover).performClick();
            });
            await("initial Discover tab", () -> main(() -> selected(original, R.id.nav_discover)));
            assertTrue(FilterListsSubscribeAllWorker.prepareForNewRun(context));
            OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(FilterListsSubscribeAllWorker.class)
                    .setInputData(FilterListsSubscribeAllWorker.buildScopeInput(
                            null, 0, 0, false, new int[]{101, 102}))
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                    .build();
            id = request.getId();
            wm.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
                    .getResult().get(10, TimeUnit.SECONDS);
            await("preparing " + id, () -> PREPARING.equals(
                    work().getProgress().getString(PROGRESS_CURRENT_NAME)));
            if (!is("blocked")) {
                // Start the foreground service while HomeActivity is still in the foreground.
                expectPost(progressTitle(), preparingBody(), true);
            }
            if (is("cancelDirectoryError")) {
                assertCancelledDirectoryFailure();
                return;
            }
            if (is("newTask")) {
                scenario.onActivity(Activity::finishAndRemoveTask);
                await("original activity destroyed and task removed", () -> main(original::isDestroyed)
                        && context.getSystemService(ActivityManager.class).getAppTasks().stream()
                        .noneMatch(task -> task.getTaskInfo().persistentId == originalTask));
            } else if (!is("foreground") && !is("blocked")) {
                global(AccessibilityService.GLOBAL_ACTION_HOME);
                await("original task stopped", () -> main(() -> ActivityLifecycleMonitorRegistry
                        .getInstance().getLifecycleStageOf(original) == Stage.STOPPED));
            }

            boolean preparing = is("foreground");
            if (!preparing) lists.countDown();
            if (is("retry")) {
                await("same request in retry backoff", () -> {
                    WorkInfo info = work();
                    return info.getState() == WorkInfo.State.ENQUEUED && info.getRunAttemptCount() > 0;
                });
            } else if (!preparing) {
                await("held named progress " + id, () -> {
                    WorkInfo info = work();
                    return info.getState() == WorkInfo.State.RUNNING
                            && info.getProgress().getInt(PROGRESS_CURRENT_ID, -1) == 102
                            && info.getProgress().getInt(PROGRESS_DONE, -1) == 1
                            && info.getProgress().getInt(PROGRESS_TOTAL, -1) == 2
                            && FIRST_NAME.equals(info.getProgress().getString(PROGRESS_CURRENT_NAME));
                });
            }
            if (is("blocked")) {
                assertBlockedInShade();
                assertFinishedStatus(original);
                return;
            }
            if (is("completed")) {
                if (requireGroupedShade) {
                    for (int i = 0; i < GROUP_FIXTURES; i++) {
                        notifications.notify("qa-shade-group", i,
                            new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.logo)
                                    .setContentTitle("QA sibling " + i).setContentText("Independent test alert")
                                    .setOnlyAlertOnce(true).build());
                        SystemClock.sleep(250);
                    }
                }
                detail.countDown();
                await("completed work before looking for its alert",
                        () -> work().getState() == WorkInfo.State.SUCCEEDED);
                if (requireGroupedShade) await("OS grouped the actual completed alert", () ->
                        Arrays.stream(notifications.getActiveNotifications()).anyMatch(n ->
                                n.getId() == ID && RESULT_NOTIFICATION_TAG.equals(n.getTag())
                                        && n.getOverrideGroupKey() != null));
            }
            String title = is("completed")
                    ? context.getString(R.string.notification_filterlists_subscribe_all_done_title) : progressTitle();
            String body = is("completed") ? DONE : is("retry") ? ERROR : preparing
                    ? preparingBody() : COUNT + BULLET + FIRST_NAME;
            HomeActivity home = tapPostedNotification(title, body, !is("completed") && !is("retry"));
            if (is("completed")) {
                assertEquals(WorkInfo.State.SUCCEEDED, work().getState());
                await("no finished-job Home status link", () -> main(() -> {
                    View link = home.findViewById(R.id.filterListsSubscribeProgressTextView);
                    return link != null && !link.isShown() && !link.isClickable();
                }));
                assertTrue(main(() -> home.findViewById(R.id.nav_discover).performClick()));
            } else {
                clickSubscriptionLink(home, is("retry") ? PREPARING : preparing
                        ? PREPARING + BULLET + PREPARING : COUNT + BULLET + FIRST_NAME);
                String line = context.getString(R.string.filterlists_status_preparing);
                if (!is("retry")) {
                    line = context.getString(R.string.filterlists_progress_with_source,
                            preparing ? line : context.getString(R.string.filterlists_progress_count_percent, 1, 2, 50),
                            preparing ? PREPARING : FIRST_NAME);
                }
                expectDiscoverStatus(home, line);
                WorkInfo.State expected = is("retry") ? WorkInfo.State.ENQUEUED : WorkInfo.State.RUNNING;
                assertEquals(expected, work().getState());
                if (is("retry")) return; // Retry is queued, not a failed or completed last run.
                if (is("cancel")) {
                    assertCancelledStatus(home);
                    return;
                }
            }
            assertFinishedStatus(home);
        } finally {
            lists.countDown();
            detail.countDown();
            try {
                if (id != null) wm.cancelWorkById(id).getResult().get(10, TimeUnit.SECONDS);
            } finally {
                FilterListsSubscribeAllWorker.resetDependenciesForTest();
                clearPosts();
                if (requestedShade && inspectShade("", "").shade) getInstrumentation().getUiAutomation()
                        .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                main(() -> {
                    HomeActivity activity = resumedHome();
                    if (activity != null) activity.finishAndRemoveTask();
                    return null;
                });
            }
        }
    }

    private HomeActivity tapPostedNotification(String title, String body, boolean ongoing)
            throws Exception {
        expectPost(title, body, ongoing);
        if (is("foreground")) {
            assertTrue("Preparing tap starts with Discover in the foreground", main(() ->
                    resumedHome() == original && original.hasWindowFocus() && selected(original, R.id.nav_discover)));
        }
        openShade();
        ShadeSample[] last = {null};
        boolean[] expanded = {false};
        try {
            await("one stable, uncovered shade row: " + title + " / " + body, () -> {
                ShadeSample now = inspectShade(title, body), previous = last[0];
                last[0] = now;
                if (!expanded[0] && now.matches == 1 && !now.truncated && now.expand != null
                        && previous != null && now.expand.equals(previous.expand)) {
                    // A compact child is not an independent click target until its group opens.
                    tap(now.expand);
                    expanded[0] = true;
                    return false;
                }
                return now.ready() && previous != null && previous.ready()
                        && now.window == previous.window && now.target.equals(previous.target);
            });
            assertTrue("Post disappeared before shade tap", matchesPost(title, body, ongoing));
            if (requireGroupedShade) assertTrue("Expected a real collapsed group expansion", expanded[0]);
            tap(last[0].target);
            await("new resumed Home tab after shade tap", () -> main(() -> {
                HomeActivity home = resumedHome();
                return home != null && home != original && selected(home, R.id.nav_home);
            }));
        } catch (AssertionError e) {
            throw new AssertionError(e.getMessage() + "\nLast selection: " + last[0]
                    + "\nNow: " + inspectShade(title, body) + "\n" + postDiagnostics(), e);
        }
        HomeActivity home = main(FilterListsNotificationNavigationInstrumentedTest::resumedHome);
        if (is("newTask")) assertTrue(main(home::getTaskId) != originalTask);
        Intent intent = main(home::getIntent);
        int taskFlags = Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK;
        assertEquals(taskFlags, intent.getFlags() & taskFlags);
        assertFalse(intent.hasExtra(HomeActivity.EXTRA_NAV_DISCOVER));
        System.out.println("bulkNotificationCase=" + mode + " workId=" + id
                + " tapped (" + (ongoing ? null : RESULT_NOTIFICATION_TAG) + "," + ID
                + ") bounds=" + last[0].target + " body=[" + body + "] -> Home");
        return home;
    }

    private void clickSubscriptionLink(HomeActivity home, String progress) throws Exception {
        String text = "FilterLists subscribing: " + progress;
        await("actual Home progress link: " + text, () -> main(() -> {
            TextView link = home.findViewById(R.id.filterListsSubscribeProgressTextView);
            if (link == null || !link.isShown() || !link.isClickable()
                    || !text.contentEquals(link.getText())) return false;
            Rect bounds = new Rect();
            link.getDrawingRect(bounds);
            link.requestRectangleOnScreen(bounds, true);
            return link.getGlobalVisibleRect(bounds);
        }));
        VisibleTextAction.click(text);
    }

    private void assertBlockedInShade() throws Exception {
        // A bounded negative observation, not notification navigation.
        openShade();
        long end = SystemClock.elapsedRealtime() + 2_000;
        boolean hadActiveRecord = false;
        do {
            ShadeSample sample = inspectShade(progressTitle(), COUNT + BULLET + FIRST_NAME);
            assertTrue("Incomplete shade observation: " + sample, sample.shade && !sample.truncated);
            hadActiveRecord |= posted(null) != null;
            assertFalse("Blocked bulk alert visible: " + sample, sample.titleSeen);
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        assertEquals(WorkInfo.State.RUNNING, work().getState());
        System.out.println("Blocked shade check for " + id + ": title absent; active record=" + hadActiveRecord);
        global(AccessibilityService.GLOBAL_ACTION_BACK);
        await("returned to Discover after blocked check", () -> main(() -> resumedHome() == original
                && original.hasWindowFocus() && selected(original, R.id.nav_discover)));
    }

    private void assertCancelledStatus(HomeActivity home) throws Exception {
        assertTrue(main(() -> {
            View cancel = home.findViewById(R.id.filterlistsCancelBulkButton);
            return cancel != null && cancel.isShown() && cancel.isEnabled() && cancel.performClick();
        }));
        await("cancelled " + id, () -> work().getState().isFinished());
        WorkInfo info = work();
        String result = context.getString(R.string.filterlists_subscribe_all_cancelled);
        // Cancellation may be committed by WorkManager first, or cooperatively by doWork.
        if (info.getState() != WorkInfo.State.CANCELLED) {
            assertEquals(WorkInfo.State.FAILED, info.getState());
            assertTrue(info.getOutputData().getBoolean(OUTPUT_CANCELLED, false));
            assertEquals(1, info.getOutputData().getInt(OUTPUT_SKIPPED_UNSUPPORTED, -1));
            String preview = info.getOutputData().getString(OUTPUT_REVIEW_PREVIEW);
            assertNotNull(preview);
            assertTrue(preview.contains(FIRST_NAME));
            result = context.getString(R.string.filterlists_subscribe_all_review_summary,
                    context.getString(R.string.filterlists_subscribe_all_cancelled_summary, 0, 0, 0, 1), preview);
        }
        await("worker removed cancelled progress notification", () -> posted(null) == null);
        assertTrue("Cancel must not publish a result alert", posted(RESULT_NOTIFICATION_TAG) == null);
        expectDiscoverStatus(home, context.getString(R.string.filterlists_last_subscription, result));
    }

    private void assertCancelledDirectoryFailure() throws Exception {
        assertTrue("Worker never entered getLists()", directoryEntered.await(10, TimeUnit.SECONDS));
        assertEquals(WorkInfo.State.RUNNING, work().getState());
        assertTrue(FilterListsSubscribeAllWorker.requestCancel(context));
        assertTrue("Unexpected result before releasing lookup", posted(RESULT_NOTIFICATION_TAG) == null);
        // Exercise the explicit cancel flag alone: cancelling the WorkRequest here would
        // mask the actual doWork() result with WorkManager's own CANCELLED state.
        lists.countDown();
        await("directory error handled by worker " + id, () -> work().getState() != WorkInfo.State.RUNNING);
        WorkInfo info = work();
        if (info.getState() == WorkInfo.State.ENQUEUED) {
            expectPost(progressTitle(), ERROR, false);
            throw new AssertionError("Cancelled lookup re-enqueued " + id + " and posted " + postDiagnostics());
        }
        assertEquals(WorkInfo.State.FAILED, info.getState());
        assertTrue("Worker must report explicit cancellation", info.getOutputData().getBoolean(OUTPUT_CANCELLED, false));
        assertTrue("Cancelled outcome was not persisted", context.getSharedPreferences("filterlists_cache",
                Context.MODE_PRIVATE).getBoolean(FilterListsSubscribeAllWorker.KEY_LAST_RUN_CANCELLED, false));
        await("cancelled foreground progress removed", () -> posted(null) == null);
        long end = SystemClock.elapsedRealtime() + 1_000;
        do {
            assertTrue("Retry alert survived cancellation: " + postDiagnostics(), posted(RESULT_NOTIFICATION_TAG) == null);
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < end);
    }

    private void assertFinishedStatus(HomeActivity home) throws Exception {
        lists.countDown();
        detail.countDown();
        await("success of " + id, () -> work().getState() == WorkInfo.State.SUCCEEDED);
        var data = work().getOutputData();
        assertEquals(1, data.getInt(OUTPUT_SKIPPED_NO_URL, -1));
        assertEquals(1, data.getInt(OUTPUT_SKIPPED_UNSUPPORTED, -1));
        assertEquals(2, data.getInt(OUTPUT_REVIEW_COUNT, -1));
        String preview = data.getString(OUTPUT_REVIEW_PREVIEW);
        assertNotNull(preview);
        assertTrue(preview.contains(FIRST_NAME) && preview.contains("Regional Ads Safe"));
        String summary = context.getString(R.string.filterlists_subscribe_all_done_summary, 0, 0, 1, 1);
        expectDiscoverStatus(home, context.getString(R.string.filterlists_last_subscription,
                context.getString(R.string.filterlists_subscribe_all_review_summary, summary, preview)));
    }

    private void expectDiscoverStatus(HomeActivity home, String text) throws Exception {
        await("Discover status: " + text, () -> main(() -> {
            TextView status = home.findViewById(R.id.filterlistsSubscribeAllStatus);
            if (resumedHome() != home || !home.hasWindowFocus() || !selected(home, R.id.nav_discover)
                    || status == null || !status.isShown() || !text.contentEquals(status.getText())) return false;
            Rect visible = new Rect();
            if (status.getHeight() > 0 && status.getGlobalVisibleRect(visible)
                    && visible.height() == status.getHeight()) return true;
            // The Discover header can start collapsed on a phone. Scroll the real list/header.
            View viewport = home.findViewById(R.id.nav_fragment_container);
            RecyclerView list = home.findViewById(R.id.filterlistsRecyclerView);
            int[] label = new int[2], container = new int[2];
            status.getLocationOnScreen(label);
            viewport.getLocationOnScreen(container);
            list.nestedScrollBy(0, label[1] - container[1] + (status.getHeight() - viewport.getHeight()) / 2);
            return false;
        }));
        System.out.println("bulkNotificationCase=" + mode + " workId=" + id + " Discover: " + text);
        UiEvidence.capture(context, "notification-" + mode + "-" + work().getState());
    }

    private WorkInfo work() throws Exception {
        List<WorkInfo> infos = wm.getWorkInfosForUniqueWork(UNIQUE_WORK_NAME).get(5, TimeUnit.SECONDS);
        assertEquals("Must be exactly one job for the UI to observe", 1, infos.size());
        assertEquals("Request replaced during navigation", id, infos.get(0).getId());
        return infos.get(0);
    }

    private void clearPosts() {
        notifications.cancel(ID);
        notifications.cancel(RESULT_NOTIFICATION_TAG, ID);
        if (requireGroupedShade) for (int i = 0; i < GROUP_FIXTURES; i++) notifications.cancel("qa-shade-group", i);
    }

    private Notification posted(String tag) {
        for (StatusBarNotification row : notifications.getActiveNotifications()) {
            if (context.getPackageName().equals(row.getPackageName()) && row.getId() == ID
                    && Objects.equals(row.getTag(), tag) && CHANNEL.equals(row.getNotification().getChannelId())) {
                return row.getNotification();
            }
        }
        return null;
    }

    private void expectPost(String title, String body, boolean ongoing) throws Exception {
        try {
            await("actual post (" + (ongoing ? null : RESULT_NOTIFICATION_TAG) + "," + ID + ") for "
                    + id + ": " + body, () -> matchesPost(title, body, ongoing));
        } catch (AssertionError e) {
            throw new AssertionError(e.getMessage() + "\n" + postDiagnostics(), e);
        }
    }

    private boolean matchesPost(String title, String body, boolean ongoing) {
        Notification n = posted(ongoing ? null : RESULT_NOTIFICATION_TAG);
        return n != null && n.contentIntent != null
                    && context.getPackageName().equals(n.contentIntent.getCreatorPackage())
                    && title.equals(String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE)))
                    && body.equals(String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TEXT)))
                    && (ongoing ? (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                    : (n.flags & Notification.FLAG_AUTO_CANCEL) != 0);
    }

    private String postDiagnostics() {
        StringBuilder log = new StringBuilder("App notification records:");
        for (String tag : new String[]{null, RESULT_NOTIFICATION_TAG}) {
            Notification n = posted(tag);
            log.append(" (").append(tag).append(',').append(ID).append(")=");
            if (n == null) log.append("absent");
            else log.append(n.extras.getCharSequence(Notification.EXTRA_TITLE)).append(" / ")
                    .append(n.extras.getCharSequence(Notification.EXTRA_TEXT)).append(" flags=").append(n.flags);
        }
        return log.toString();
    }

    private void openShade() throws Exception {
        var ui = getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo info = ui.getServiceInfo();
        int needed = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        addedAccessFlags = needed & ~info.flags;
        info.flags |= needed;
        ui.setServiceInfo(info);
        requestedShade = true;
        global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        try {
            await("notification shade window", () -> inspectShade("", "").shade);
        } catch (AssertionError e) {
            throw new AssertionError(e.getMessage() + "\n" + inspectShade("", ""), e);
        }
    }

    @After public void restoreAccessibilityFlags() {
        if (addedAccessFlags == 0) return;
        var ui = getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags &= ~addedAccessFlags;
        ui.setServiceInfo(info);
    }

    private static void tap(Rect target) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.centerX(), target.centerY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try {
                assertTrue("System UI row tap", getInstrumentation().getUiAutomation().injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
        }
    }

    private static ShadeSample inspectShade(String title, String body) {
        ShadeSample sample = new ShadeSample();
        List<AccessibilityWindowInfo> windows = getInstrumentation().getUiAutomation().getWindows();
        Region covered = new Region();
        try {
            // Windows arrive in descending layer order. RemoteViews descendants do not need
            // to have System UI's package, and the notification window need not be active.
            for (AccessibilityWindowInfo w : windows) {
                Region region = new Region();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) w.getRegionInScreen(region);
                else {
                    Rect bounds = new Rect();
                    w.getBoundsInScreen(bounds);
                    region.set(bounds);
                }
                AccessibilityNodeInfo root = w.getRoot();
                try {
                    sample.note("window " + w.getId() + " type=" + w.getType() + " " + w.getTitle()
                            + " " + region.getBounds() + " root=" + (root == null ? "null" : root.getPackageName()));
                    boolean namedShade = "NotificationShade".equalsIgnoreCase(
                            String.valueOf(w.getTitle()).replace(" ", ""));
                    if (root != null && (namedShade || w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM
                            || SYSTEM_UI.equals(String.valueOf(root.getPackageName())))) {
                        RowScan scan = new RowScan(title, body, sample);
                        scan.shade = namedShade && root.isVisibleToUser();
                        scan.visit(root, 0, false);
                        if (scan.shade) {
                            sample.shade = true;
                            sample.truncated |= scan.truncated;
                            sample.titleSeen |= scan.titleSeen;
                            sample.matches += scan.matches;
                            if (scan.expand != null && region.contains(scan.expand.centerX(), scan.expand.centerY())
                                    && !covered.contains(scan.expand.centerX(), scan.expand.centerY())) {
                                sample.expand = scan.expand;
                            }
                            if (!scan.compact && scan.target != null && region.contains(scan.target.centerX(), scan.target.centerY())
                                    && !covered.contains(scan.target.centerX(), scan.target.centerY())) {
                                sample.target = scan.target;
                                sample.window = w.getId();
                            }
                        }
                    }
                } finally {
                    if (root != null) root.recycle();
                }
                covered.op(region, Region.Op.UNION);
            }
        } finally {
            for (AccessibilityWindowInfo w : windows) w.recycle();
        }
        return sample;
    }

    private static final class ShadeSample {
        boolean shade, titleSeen, truncated;
        int matches, window = -1;
        Rect target, expand;
        final StringBuilder windows = new StringBuilder(), labels = new StringBuilder(), other = new StringBuilder();
        void note(String message) {
            if (windows.length() < 1200) windows.append('\n').append(shortLabel(message));
        }
        boolean ready() { return shade && !truncated && matches == 1 && target != null; }
        @Override public String toString() {
            return "shade=" + shade + " titleSeen=" + titleSeen + " matches=" + matches
                    + " truncated=" + truncated + " target=" + target + " expand=" + expand
                    + windows + labels.toString() + other;
        }
    }

    private static String shortLabel(String s) {
        return s.substring(0, Math.min(s.length(), 180)).replace('\n', ' ');
    }

    private static final class Fields {
        Rect title, body;
        void merge(Fields other) {
            if (other.title != null) title = other.title;
            if (other.body != null) body = other.body;
        }
    }

    private static final class RowScan {
        final Pattern title, body, joined;
        final ShadeSample sample;
        int nodes, matches;
        boolean truncated, shade, titleSeen, compact;
        Rect target, expand;
        RowScan(String t, String b, ShadeSample sample) {
            this.title = field(t);
            this.body = field(b);
            this.joined = field(t + " " + b);
            this.sample = sample;
        }
        // Accept whole accessibility fields, including comma/newline-grouped descriptions.
        // A partial title, truncated body or text in a neighbouring row is not a match.
        private static Pattern field(String s) {
            return Pattern.compile("(?:^|[,;:|\u2022\\n])[ \\t]*" + Pattern.quote(s)
                    + "[ \\t]*(?=$|[,;:|\u2022\\n])");
        }
        Fields visit(AccessibilityNodeInfo n, int depth, boolean inStack) {
            Fields fields = new Fields();
            if (++nodes > 1500 || depth > 60) { truncated = true; return fields; }
            String res = String.valueOf(n.getViewIdResourceName());
            String entry = res.substring(res.lastIndexOf('/') + 1);
            boolean stack = entry.equals("notification_stack_scroller") || entry.equals("notification_panel");
            boolean outerRow = entry.equals("expandableNotificationRow")
                    || String.valueOf(n.getClassName()).endsWith("ExpandableNotificationRow");
            boolean template = entry.equals("status_bar_latest_event_content") || entry.equals("notification_main_column");
            boolean visible = n.isVisibleToUser();
            shade |= visible && (outerRow || stack);
            Rect bounds = new Rect();
            n.getBoundsInScreen(bounds);
            String text = clean(n.getText()), desc = clean(n.getContentDescription());
            if (visible && !bounds.isEmpty()) {
                for (String label : new String[]{text, desc}) {
                    if (label.isEmpty()) continue;
                    boolean pair = joined.matcher(label).find();
                    if (pair || title.matcher(label).find()) { fields.title = bounds; titleSeen = true; }
                    if (pair || body.matcher(label).find()) {
                        fields.body = bounds;
                        if ("com.android.systemui:id/notification_text".equals(res)) {
                            compact = true;
                            expand = findGroupExpand(n);
                        }
                    }
                }
            }
            boolean grouped = fields.title != null && fields.body != null;
            boolean rowDetail = outerRow || template || fields.title != null || fields.body != null
                    || (inStack && (!text.isEmpty() || !desc.isEmpty()));
            StringBuilder log = rowDetail ? sample.labels : sample.other;
            if ((rowDetail || !text.isEmpty() || !desc.isEmpty()) && log.length() < (rowDetail ? 3200 : 700)) {
                log.append('\n').append(shortLabel(n.getPackageName() + " " + res + " " + bounds
                        + " visible=" + visible + " text=[" + text + "] desc=[" + desc + "]"));
            }
            int before = matches;
            for (int i = 0; i < n.getChildCount() && nodes < 1500; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child == null) continue;
                try { fields.merge(visit(child, depth + 1, inStack || stack)); }
                finally { child.recycle(); }
            }
            if (nodes >= 1500) truncated = true;
            if (before == matches && visible && !stack && depth > 0 && fields.title != null && fields.body != null
                    && (outerRow || template || grouped || (inStack && n.isClickable()))) {
                Rect hit = new Rect(fields.body);
                if (hit.intersect(bounds)) { target = hit; matches++; }
            }
            // Do not pool evidence from different notification rows at the stack/window.
            return outerRow || stack || matches != before ? new Fields() : fields;
        }
        private static Rect findGroupExpand(AccessibilityNodeInfo compactText) {
            AccessibilityNodeInfo parent = compactText.getParent();
            try {
                while (parent != null) {
                    String res = String.valueOf(parent.getViewIdResourceName());
                    if (res.endsWith("/notification_stack_scroller") || res.endsWith("/notification_panel")) break;
                    if (res.endsWith("/expandableNotificationRow")) {
                        List<AccessibilityNodeInfo> buttons = parent.findAccessibilityNodeInfosByViewId(
                                "android:id/expand_button");
                        try {
                            for (AccessibilityNodeInfo button : buttons) {
                                if (!button.isVisibleToUser() || !"Expand".contentEquals(
                                        String.valueOf(button.getContentDescription()))) continue;
                                Rect bounds = new Rect();
                                button.getBoundsInScreen(bounds);
                                if (!bounds.isEmpty()) return bounds;
                            }
                        } finally {
                            for (AccessibilityNodeInfo button : buttons) button.recycle();
                        }
                    }
                    AccessibilityNodeInfo next = parent.getParent();
                    parent.recycle();
                    parent = next;
                }
            } finally {
                if (parent != null) parent.recycle();
            }
            return null;
        }
        private static String clean(CharSequence value) {
            return value == null ? "" : value.toString().replace('\u00a0', ' ').trim();
        }
    }

    private static void global(int action) {
        assertTrue("System action " + action, getInstrumentation().getUiAutomation().performGlobalAction(action));
    }

    private static HomeActivity resumedHome() {
        for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
            if (activity instanceof HomeActivity) return (HomeActivity) activity;
        }
        return null;
    }

    private static boolean selected(HomeActivity activity, int tab) {
        BottomNavigationView nav = activity.findViewById(R.id.bottom_navigation);
        return nav != null && nav.getSelectedItemId() == tab;
    }

    private static <T> T main(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(action.get()));
        return result.get();
    }

    private interface Check { boolean matches() throws Exception; }

    private static void await(String description, Check check) throws Exception {
        long end = SystemClock.elapsedRealtime() + 20_000;
        do {
            if (check.matches()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("Timed out waiting for " + description);
    }

    private boolean is(String name) { return name.equals(mode); }
    private String progressTitle() { return context.getString(R.string.notification_filterlists_subscribe_all_title); }
    private String preparingBody() { return PREPARING + BULLET + context.getString(R.string.filterlists_import); }

    private final class Fixture implements Dependencies, DirectoryClient {
        @Override public SubscribeAllRecorder createRecorder(Context c) {
            return SubscribeAllRecorder.create(AppDatabase.getInstance(c).hostsSourceDao());
        }
        @Override public DirectoryClient createDirectoryClient(Context c) { return this; }
        @Override public SharedPreferences getCachePreferences(Context c) {
            return c.getSharedPreferences("filterlists_cache", Context.MODE_PRIVATE);
        }
        @Override public void enqueueUpdateNow(Context c) {
            throw new AssertionError("No new subscription expected");
        }
        @Override public List<FilterListsDirectoryApi.ListSummary> getLists() throws IOException {
            directoryEntered.countDown();
            waitForRelease(lists);
            if (is("retry") || is("cancelDirectoryError")) throw new IOException("Fixture directory unavailable");
            return FilterListsDirectoryApi.parseListsJson(getCachePreferences(context).getString("listsJson", ""));
        }
        @Override public FilterListsDirectoryApi.ListDetails getListDetails(int listId) throws IOException {
            waitForRelease(detail);
            return new FilterListsDirectoryApi.ListDetails(listId, "Regional Ads Safe", "",
                    new int[]{1}, Collections.emptyList());
        }
    }

    private static void waitForRelease(CountDownLatch gate) throws IOException {
        try {
            if (!gate.await(90, TimeUnit.SECONDS)) throw new AssertionError("Notification fixture gate timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
