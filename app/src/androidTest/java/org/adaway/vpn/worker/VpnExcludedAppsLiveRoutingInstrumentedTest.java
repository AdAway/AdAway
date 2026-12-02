package org.adaway.vpn.worker;

import static android.net.NetworkCapabilities.TRANSPORT_VPN;
import static org.adaway.db.entity.HostsSource.USER_SOURCE_ID;
import static org.adaway.model.adblocking.AdBlockMethod.VPN;
import static org.adaway.vpn.VpnStatus.STOPPED;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.InetAddresses;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.ResultReceiver;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.WorkManager;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.ListType;
import org.adaway.helper.PreferenceHelper;
import org.adaway.ui.prefs.exclusion.PrefsVpnExcludedAppsActivity;
import org.adaway.util.Constants;
import org.adaway.vpn.VpnServiceControls;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Disposable, idle device only. See scripts/tests/fixtures/vpn-exclusion-probe. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class VpnExcludedAppsLiveRoutingInstrumentedTest {
    private static final String REDIRECT = "203.0.113.42";
    private static final String[] HOSTS = {"example.com", "example.org"};
    private static final String[] PROBES = {"org.adaway.qa.exclusion.a", "org.adaway.qa.exclusion.b"};
    private static final String COMPONENT = "org.adaway.qa.exclusionprobe.ProbeActivity";
    private static final long PROBE_WINDOW_MS = 15_000;
    private AdAwayApplication app;
    private ConnectivityManager cm;
    private WorkManager work;

    @Test(timeout = 240_000)
    public void bothProbeUidsBypassAfterSelectAndResolveRedirectAfterDeselect() throws Exception {
        assumeTrue("Requires disposable emulators and public DNS: opt in explicitly",
                "true".equals(InstrumentationRegistry.getArguments().getString("adawayLiveExclusionProbe")));
        long started = SystemClock.elapsedRealtime();
        app = ApplicationProvider.getApplicationContext();
        cm = app.getSystemService(ConnectivityManager.class);
        work = WorkManager.getInstance(app);
        assumeIdleAndConsented();
        Set<String> visible = new HashSet<>();
        for (ApplicationInfo info : app.getPackageManager().getInstalledApplications(0)) {
            if ((info.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !app.getPackageName().equals(info.packageName))
                visible.add(info.packageName);
        }
        Set<Integer> uids = new HashSet<>();
        uids.add(app.getApplicationInfo().uid);
        for (String pkg : PROBES) {
            assertTrue("Install launchable probe " + pkg, visible.contains(pkg));
            assertTrue("Probe needs a distinct UID: " + pkg,
                    uids.add(app.getPackageManager().getApplicationInfo(pkg, 0).uid));
        }
        Network upstream = cm.getActiveNetwork();
        assertNotNull("Need a working default network", upstream);
        Set<String> baseline = lookup(HOSTS[0]);
        assertPublicAnswers(baseline);
        evidence("No-VPN baseline " + HOSTS[0] + " net=" + upstream + " A=" + baseline);

        AppDatabase db = AppDatabase.getInstance(app);
        assumeTrue("Initialize the AdAway USER source first",
                db.hostsSourceDao().getById(USER_SOURCE_ID).isPresent());
        SharedPreferences prefs = app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE);
        String method = app.getString(R.string.pref_ad_block_method_key);
        String status = app.getString(R.string.pref_vpn_service_status_key);
        String user = app.getString(R.string.pref_vpn_excluded_user_apps_key);
        String system = app.getString(R.string.pref_vpn_excluded_system_apps_key);
        SharedPreferences.Editor restore = prefs.edit().remove(method).remove(user).remove(system).remove(status);
        if (prefs.contains(method)) restore.putInt(method, prefs.getInt(method, 0));
        if (prefs.contains(status)) restore.putInt(status, prefs.getInt(status, 0));
        if (prefs.contains(system)) restore.putString(system, prefs.getString(system, null));
        if (prefs.contains(user)) restore.putStringSet(user, new HashSet<>(PreferenceHelper.getVpnExcludedApps(app)));

        int[] ids = new int[HOSTS.length];
        db.runInTransaction(() -> {
            for (String host : HOSTS)
                assumeTrue("Will not replace existing USER rule for " + host, !db.hostsListItemDao().getHostId(host).isPresent());
            for (int i = 0; i < HOSTS.length; i++) {
                HostListItem rule = new HostListItem();
                rule.setSourceId(USER_SOURCE_ID);
                rule.setHost(HOSTS[i]);
                rule.setType(ListType.REDIRECTED);
                rule.setRedirection(REDIRECT);
                rule.setEnabled(true);
                db.hostsListItemDao().insert(rule);
                ids[i] = db.hostsListItemDao().getHostId(HOSTS[i]).get();
            }
        });
        try {
            app.getSourceModel().syncHostEntries();
            assertTrue(prefs.edit().putInt(method, VPN.toCode()).putString(system, "none")
                    .putStringSet(user, Collections.emptySet()).commit());
            try (ActivityScenario<PrefsVpnExcludedAppsActivity> picker =
                         ActivityScenario.launch(PrefsVpnExcludedAppsActivity.class)) {
                long previousTunnel = -1;
                for (int i = 0; i < HOSTS.length; i++) {
                    boolean select = i == 0;
                    assumeIdleAndConsented();
                    VpnExcludedAppsBulkUiInstrumentedTest.assertSwitches(picker, visible,
                            select ? Collections.emptySet() : visible);
                    VpnExcludedAppsBulkUiInstrumentedTest.clickBulkAction(picker, select);
                    Set<String> checked = select ? visible : Collections.emptySet();
                    assertEquals("UI action persisted", checked, prefs.getStringSet(user, null));
                    VpnExcludedAppsBulkUiInstrumentedTest.assertSwitches(picker, visible, checked);
                    VpnExcludedAppsBulkUiInstrumentedTest.awaitFocusedPicker(picker);
                    // Claim cleanup before start, including a partially successful service launch.
                    assumeIdleAndConsented();
                    try {
                        assertTrue("VPN start rejected", VpnServiceControls.start(app));
                        await("established AdAway tunnel with advertised DNS", () -> installedTunnel() != null);
                        Network tunnel = installedTunnel();
                        assertNotNull("Lost VPN after establishment", tunnel);
                        assertNotEquals("Need a newly established tunnel", previousTunnel, tunnel.getNetworkHandle());
                        previousTunnel = tunnel.getNetworkHandle();
                        VpnExclusionDnsDiagnostics.assertRule(app, db, ids[i], HOSTS[i], REDIRECT);
                        VpnExclusionDnsDiagnostics.assertTunnelUdp(tunnel, cm.getLinkProperties(tunnel),
                                HOSTS[i], REDIRECT);
                        Set<String> failures = new HashSet<>();
                        observeOwnerDefault(HOSTS[i], "before clients", failures);
                        for (String pkg : PROBES) {
                            if (!observeProbe(picker, pkg, select, started, upstream, tunnel, baseline))
                                failures.add("resolver did not converge: " + pkg + " " + HOSTS[i]);
                        }
                        observeOwnerDefault(HOSTS[i], "after clients", failures);
                        assertTrue("DNS evidence failed: " + failures, failures.isEmpty());
                    } finally {
                        try {
                            VpnServiceControls.stop(app);
                            await("owned VPN service and network to stop", () ->
                                    PreferenceHelper.getVpnServiceStatus(app) == STOPPED && !serviceAlive() && !hasVpn());
                        } finally {
                            work.cancelUniqueWork("vpnHeartbeat").getResult().get(5, TimeUnit.SECONDS);
                        }
                    }
                }
            }
        } finally {
            try {
                db.runInTransaction(() -> {
                    for (int i = 0; i < HOSTS.length; i++)
                        db.getOpenHelper().getWritableDatabase().execSQL(
                                "DELETE FROM hosts_lists WHERE id=? AND source_id=? AND host=? AND redirection=?",
                                new Object[]{ids[i], USER_SOURCE_ID, HOSTS[i], REDIRECT});
                });
                app.getSourceModel().syncHostEntries();
                for (String host : HOSTS)
                    assertFalse("Owned USER redirect still present: " + host, db.hostsListItemDao().getHostId(host).isPresent());
            } finally {
                assertTrue("Restore exclusion and service preferences", restore.commit());
            }
        }
    }

    private void assumeIdleAndConsented() throws Exception {
        // The secure key is not app-readable on every target SDK. Observe it as shell, never set it.
        ParcelFileDescriptor pipe = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .executeShellCommand("settings --user current get secure always_on_vpn_app");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(pipe)))) {
            assumeTrue("Always-on VPN is configured or cannot be checked", "null".equals(reader.readLine()));
        }
        assumeTrue("Will not take over an existing tunnel or AdAway service",
                !hasVpn() && !serviceAlive() && PreferenceHelper.getVpnServiceStatus(app) == STOPPED);
        assumeTrue("Will not take over existing VPN heartbeat work",
                work.getWorkInfosForUniqueWork("vpnHeartbeat").get(5, TimeUnit.SECONDS).stream()
                        .allMatch(info -> info.getState().isFinished()));
        assumeTrue("Grant AdAway VPN consent first", android.net.VpnService.prepare(app) == null);
    }

    @SuppressWarnings("deprecation")
    private boolean serviceAlive() {
        return app.getSystemService(ActivityManager.class).getRunningServices(Integer.MAX_VALUE).stream()
                .anyMatch(s -> s.service.getPackageName().equals(app.getPackageName())
                        && s.service.getClassName().equals(org.adaway.vpn.VpnService.class.getName()));
    }

    private boolean hasVpn() {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private Network installedTunnel() {
        if (!VpnServiceControls.isTunnelEstablished(app)) return null;
        Network found = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasTransport(TRANSPORT_VPN)) continue;
            // Pre-S ownership uses the foreground service check in isTunnelEstablished and
            // the no-existing-VPN preflight. Never choose between simultaneous VPNs.
            if (found != null || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && caps.getOwnerUid() != app.getApplicationInfo().uid)) return null;
            LinkProperties link = cm.getLinkProperties(n);
            if (link == null || link.getInterfaceName() == null
                    || !link.getInterfaceName().matches("tun[0-9]+") || link.getDnsServers().isEmpty()) return null;
            found = n;
        }
        return found;
    }

    private void observeOwnerDefault(String host, String when, Set<String> failures) throws Exception {
        // The VPN owner's default resolver is not an independent included client. Compare its
        // real answer to the wire control, without inferring a route from that answer alone.
        String label = "Owner unbound (" + when + ") uid=" + app.getApplicationInfo().uid
                + " default=" + cm.getActiveNetwork() + " host=" + host;
        try {
            Set<String> answers = lookup(host);
            boolean redirected = Collections.singleton(REDIRECT).equals(answers);
            evidence(label + " A=" + answers + (redirected ? " matches tunnel" : " differs from tunnel"));
            if (!redirected) assertPublicAnswers(answers);
        } catch (ExecutionException | TimeoutException | AssertionError e) {
            evidence(label + " failed: " + e);
            failures.add(label + ": " + e);
        }
    }

    private boolean observeProbe(ActivityScenario<PrefsVpnExcludedAppsActivity> picker, String pkg,
                                 boolean select, long testStart, Network upstream, Network tunnel,
                                 Set<String> baseline) throws Exception {
        String host = HOSTS[select ? 0 : 1];
        int uid = app.getPackageManager().getApplicationInfo(pkg, 0).uid;
        long expectedNetwork = (select ? upstream : tunnel).getNetworkHandle();
        long start = SystemClock.elapsedRealtime();
        long deadline = start + PROBE_WINDOW_MS;
        int consecutive = 0;
        int mismatches = 0;
        for (int attempt = 1; deadline - SystemClock.elapsedRealtime() >= 1_000; attempt++) {
            assertEquals("Cannot sample a retired tunnel", tunnel, installedTunnel());
            Bundle reply = probe(picker, pkg, select, deadline);
            assertEquals(host, reply.getString("host"));
            assertEquals(pkg, reply.getString("package"));
            assertEquals(uid, reply.getInt("uid", -1));
            assertEquals(pkg + (select ? ":upstream" : ":redirect"), reply.getString("process"));
            assertTrue("Probe must be fresh this run; force-stop fixtures before rerunning",
                    reply.getInt("pid") > 0 && reply.getLong("born") >= testStart);
            assertEquals("DNS rcode", 0, reply.getInt("rcode", -1));
            assertNotNull("Missing A answers", reply.getStringArrayList("answers"));
            Set<String> answers = new HashSet<>(reply.getStringArrayList("answers"));
            assertFalse("Empty answers cannot demonstrate routing", answers.isEmpty());
            boolean redirected = answers.equals(Collections.singleton(REDIRECT));
            if (!redirected) assertPublicAnswers(answers);
            assertTrue("Missing probe transport", reply.containsKey("vpn"));
            boolean correctNetwork = reply.getBoolean("vpn") == !select && reply.getLong("network") == expectedNetwork;
            boolean correctAnswers = select ? !redirected && !Collections.disjoint(baseline, answers) : redirected;
            boolean match = correctNetwork && correctAnswers;
            consecutive = match ? consecutive + 1 : 0;
            if (!match) mismatches++;
            evidence("Client unbound uid=" + uid + " host=" + host + " attempt=" + attempt
                    + " elapsedMs=" + (SystemClock.elapsedRealtime() - start) + " A=" + answers
                    + " default=" + reply.getLong("network") + " vpn=" + reply.getBoolean("vpn")
                    + " expectedNetwork=" + expectedNetwork + " matchesInARow=" + consecutive
                    + " observedMismatches=" + mismatches);
            assertEquals("Tunnel changed during probe", tunnel, installedTunnel());
            if (consecutive == 2 && SystemClock.elapsedRealtime() <= deadline) return true;
            SystemClock.sleep(Math.min(750, Math.max(0, deadline - SystemClock.elapsedRealtime())));
        }
        return false;
    }

    private static Bundle probe(ActivityScenario<PrefsVpnExcludedAppsActivity> picker,
                                String pkg, boolean select, long deadline) throws Exception {
        CompletableFuture<Bundle> result = new CompletableFuture<>();
        ResultReceiver receiver = new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (data != null) data.size(); // Unparcel before emitting the evidence line.
                evidence("probe=" + pkg + " condition=" + (select ? "select" : "deselect") + " " + data);
                if (code == Activity.RESULT_OK && data != null) result.complete(data);
                else result.completeExceptionally(new AssertionError("Probe failed: " + data));
            }
        };
        // Preserve the callback binder without putting an instrumentation-only class name in the Intent.
        Parcel parcel = Parcel.obtain();
        ResultReceiver reply;
        try {
            receiver.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            reply = ResultReceiver.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
        assertEquals("Probe reply must be a framework Parcelable", ResultReceiver.class, reply.getClass());
        picker.onActivity(a -> a.startActivity(new Intent().setClassName(pkg,
                COMPONENT + (select ? "" : "$Redirect")).putExtra("reply", reply)));
        Bundle data = result.get(Math.max(1, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
        VpnExcludedAppsBulkUiInstrumentedTest.awaitFocusedPicker(picker);
        return data;
    }

    private static Set<String> lookup(String host) throws Exception {
        CompletableFuture<Set<String>> result = new CompletableFuture<>();
        CancellationSignal cancel = new CancellationSignal();
        try {
            DnsResolver.getInstance().query(null, host, DnsResolver.TYPE_A,
                    DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE,
                    Runnable::run, cancel, new DnsResolver.Callback<List<InetAddress>>() {
                        public void onAnswer(List<InetAddress> ips, int rcode) {
                            Set<String> answers = new HashSet<>();
                            for (InetAddress ip : ips) answers.add(ip.getHostAddress());
                            if (rcode == 0 && !answers.isEmpty()) result.complete(answers);
                            else result.completeExceptionally(new AssertionError(host + " rcode=" + rcode + " A=" + answers));
                        }
                        public void onError(DnsResolver.DnsException e) { result.completeExceptionally(e); }
                    });
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            cancel.cancel();
        }
    }

    private static void assertPublicAnswers(Set<String> answers) {
        assertFalse("Empty answer is not bypass", answers.isEmpty());
        for (String answer : answers) {
            InetAddress ip = InetAddresses.parseNumericAddress(answer);
            int first = ip.getAddress()[0] & 255;
            int second = ip.getAddress()[1] & 255;
            assertTrue("Expected upstream public IPv4, got " + answer,
                    ip instanceof Inet4Address && !ip.isSiteLocalAddress() && !ip.isLinkLocalAddress()
                            && !ip.isLoopbackAddress() && first > 0 && first < 224
                            && !(first == 100 && second >= 64 && second <= 127)
                            && !(first == 198 && (second == 18 || second == 19))
                            && !answer.startsWith("192.0.0.") && !REDIRECT.equals(answer)
                            && !answer.startsWith("192.0.2.") && !answer.startsWith("198.51.100.")
                            && !answer.startsWith("203.0.113."));
        }
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Timed out waiting for " + what);
    }

    static void evidence(String line) {
        Bundle status = new Bundle();
        status.putString("vpnExclusionEvidence", line);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }
}
