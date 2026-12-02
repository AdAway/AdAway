package org.adaway.ui.hosts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Layout;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;

import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.testing.VisibleTextAction;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** A restored document address is not an OS read grant; show the recovery instruction in full. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class RestoredFileGuidanceInstrumentedTest {
    private static final String LABEL = "Restored local hosts file";
    private static final long TIMEOUT_MS = 15_000;
    private final Context context = ApplicationProvider.getApplicationContext();
    private final List<HostsSource> previouslyEnabled = new ArrayList<>();
    private HostsSourceDao sources;
    private File fixture;
    private Uri document;

    @Before public void prepare() throws Exception {
        InstrumentedTestState.resetForPassiveRootUi(context, "prepare restored file guidance");
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        sources = AppDatabase.getInstance(context).hostsSourceDao();
        previouslyEnabled.addAll(sources.getEnabled());
        for (HostsSource source : previouslyEnabled) sources.setSourceEnabled(source.getId(), false);
        File directory = context.getExternalMediaDirs()[0];
        assertNotNull("Primary shared storage is required", directory);
        fixture = File.createTempFile("adaway-restored-guidance-", ".txt", directory);
        Files.write(fixture.toPath(), "0.0.0.0 restored-guidance.example\n".getBytes(StandardCharsets.UTF_8));
        String relative = fixture.getAbsolutePath().substring(
                Environment.getExternalStorageDirectory().getAbsolutePath().length() + 1);
        document = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:" + relative);
        assertFalse("Fixture must have no persisted document grant",
                context.getContentResolver().getPersistedUriPermissions().stream()
                        .anyMatch(p -> p.isReadPermission() && document.equals(p.getUri())));
        HostsSource restored = new HostsSource();
        restored.setLabel(LABEL);
        restored.setUrl(document.toString());
        restored.setEnabled(true);
        sources.insert(restored);
    }

    @After public void cleanUp() throws Exception {
        InstrumentedTestState.resetForPassiveRootUi(context, "finish restored file guidance");
        if (sources != null) {
            if (document != null) sources.getByUrl(document.toString()).ifPresent(sources::delete);
            for (HostsSource source : previouslyEnabled) sources.setSourceEnabled(source.getId(), true);
        }
        if (fixture != null) Files.deleteIfExists(fixture.toPath());
    }

    @Test(timeout = 60_000)
    public void refreshingRestoredDocumentShowsCompletePickerGuidance() {
        try (ActivityScenario<HostsSourcesActivity> scenario =
                     ActivityScenario.launch(HostsSourcesActivity.class)) {
            scenario.onActivity(activity -> {
                Toolbar toolbar = activity.findViewById(androidx.appcompat.R.id.action_bar);
                assertNotNull("Standalone Sources action bar must be present", toolbar);
                assertTrue("Sources update menu must open", toolbar.showOverflowMenu());
            });
            VisibleTextAction.click(context.getString(R.string.menu_update_all));
            long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
            String failure = null;
            while (SystemClock.uptimeMillis() < deadline) {
                failure = sources.getByUrl(document.toString()).orElseThrow().getLastDownloadError();
                if (failure != null) break;
                SystemClock.sleep(50);
            }
            assertNotNull("Refresh must record the actual framework document denial", failure);
            assertTrue("Expected the OS picker-grant denial, got: " + failure,
                    failure.contains("ACTION_OPEN_DOCUMENT"));

            AtomicBoolean rendered = new AtomicBoolean();
            deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
            while (!rendered.get() && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity(activity -> {
                    RecyclerView list = activity.findViewById(R.id.hosts_sources_list);
                    if (list.getAdapter() == null || list.getAdapter().getItemCount() == 0) return;
                    int position = list.getAdapter().getItemCount() - 1;
                    list.scrollToPosition(position);
                    RecyclerView.ViewHolder row = list.findViewHolderForAdapterPosition(position);
                    if (row == null) return;
                    TextView label = row.itemView.findViewById(R.id.sourceLabel);
                    if (label == null || !LABEL.contentEquals(label.getText())) return;
                    TextView error = row.itemView.findViewById(R.id.sourceDownloadError);
                    if (error == null || !error.isShown() || error.getLayout() == null) return;
                    String expected = activity.getString(R.string.source_edit_file_grant_denied);
                    if (!expected.contentEquals(error.getText())) return;
                    Rect visible = new Rect();
                    if (!error.getGlobalVisibleRect(visible) || visible.height() < error.getHeight()) return;
                    Layout layout = error.getLayout();
                    assertTrue("Guidance must occupy rendered lines", layout.getLineCount() > 0);
                    for (int line = 0; line < layout.getLineCount(); line++) {
                        assertEquals("Picker guidance must not be ellipsized", 0,
                                layout.getEllipsisCount(line));
                    }
                    assertEquals("The whole instruction must be laid out", expected.length(),
                            layout.getLineEnd(layout.getLineCount() - 1));
                    assertFalse(error.getText().toString().contains("ProcessRecord"));
                    assertFalse(error.getText().toString().contains("Permission Denial"));
                    rendered.set(true);
                });
                if (!rendered.get()) SystemClock.sleep(50);
            }
            assertTrue("Complete file-picker recovery guidance must be visible", rendered.get());
            UiEvidence.capture(context, "restored-file-refresh-picker-guidance");
            System.out.println("Restored FILE refresh: OS grant denied; complete picker guidance "
                    + "visible without raw provider/process details.");
        }
    }
}
