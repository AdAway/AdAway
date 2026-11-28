package org.adaway.ui.hosts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.app.TaskStackBuilder;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

import androidx.appcompat.widget.Toolbar;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.adaway.R;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.source.SourceEditActivity;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class SourcesParentStackInstrumentedTest {
    @Test public void editorUpThenSourcesUpReturnsToSingleHome() {
        navigateParentStack(true);
    }

    @Test public void editorUpThenSourcesBackReturnsToSingleHome() {
        navigateParentStack(false);
    }

    private void navigateParentStack(boolean useUp) {
        Context context = ApplicationProvider.getApplicationContext();
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        InstrumentedTestState.resetForPassiveRootUi(context, "prepare Sources parent stack");
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        TaskStackBuilder stack = TaskStackBuilder.create(context)
                .addNextIntentWithParentStack(new Intent(context, SourceEditActivity.class));
        assertEquals(3, stack.getIntentCount());
        assertEquals(HomeActivity.class.getName(), stack.editIntentAt(0).getComponent().getClassName());
        assertEquals(HostsSourcesActivity.class.getName(), stack.editIntentAt(1).getComponent().getClassName());
        stack.editIntentAt(0).addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        int taskId = -1;
        try {
            stack.startActivities();
            SourceEditActivity editor = resumed(SourceEditActivity.class, -1);
            taskId = editor.getTaskId();
            tapUp(inst, editor);
            HostsSourcesActivity sources = resumed(HostsSourcesActivity.class, taskId);
            inst.runOnMainSync(() -> {
                Toolbar bar = sources.findViewById(androidx.appcompat.R.id.action_bar);
                assertEquals(sources.getString(R.string.hosts_title), bar.getTitle());
                assertTrue(bar.getMenu().findItem(R.id.action_hosts_check_updates).isVisible());
                assertTrue(sources.findViewById(R.id.hosts_sources_add).isShown());
            });
            if (useUp) tapUp(inst, sources);
            else inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            HomeActivity home = resumed(HomeActivity.class, taskId);
            assertTrue("Only the original task root may remain after returning", home.isTaskRoot());
            assertEquals(1, findTask(context, taskId).getTaskInfo().numActivities);
        } finally {
            ActivityManager.AppTask task = findTask(context, taskId);
            if (task != null) task.finishAndRemoveTask();
            InstrumentedTestState.resetForPassiveRootUi(context, "restore after Sources parent stack");
        }
    }

    private static ActivityManager.AppTask findTask(Context context, int id) {
        return context.getSystemService(ActivityManager.class).getAppTasks().stream()
                .filter(task -> task.getTaskInfo().taskId == id).findFirst().orElse(null);
    }

    private static void tapUp(Instrumentation inst, Activity screen) {
        inst.runOnMainSync(() -> {
            Toolbar bar = screen.findViewById(androidx.appcompat.R.id.action_bar);
            assertNotNull(bar);
            assertNotNull(bar.getNavigationContentDescription());
            ArrayList<View> candidates = new ArrayList<>();
            bar.findViewsWithText(candidates, bar.getNavigationContentDescription(),
                    View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue("The toolbar must expose a visible Up action", candidates.stream()
                    .anyMatch(view -> view.isShown() && view.isEnabled() && view.performClick()));
        });
    }

    private static <T extends Activity> T resumed(Class<T> type, int taskId) {
        AtomicReference<T> match = new AtomicReference<>();
        long end = SystemClock.elapsedRealtime() + 6000;
        do {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .stream().filter(type::isInstance).map(type::cast)
                            .filter(a -> (taskId < 0 || a.getTaskId() == taskId) && a.hasWindowFocus())
                            .findFirst().ifPresent(match::set));
            if (match.get() == null) SystemClock.sleep(25);
        } while (match.get() == null && SystemClock.elapsedRealtime() < end);
        assertNotNull("Expected resumed " + type.getSimpleName() + " in task " + taskId, match.get());
        return match.get();
    }
}
