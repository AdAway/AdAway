package org.adaway.qa.exclusionprobe;

import android.app.Activity;
import android.app.Application;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.ResultReceiver;
import android.util.Log;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/** The exported components can only look up these two fixed names. No URL or server input. */
public class ProbeActivity extends Activity {
    public static final class Redirect extends ProbeActivity {}

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CancellationSignal cancel = new CancellationSignal();
    private final Bundle report = new Bundle();
    private boolean done;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        String host = this instanceof Redirect ? "example.org" : "example.com";
        report.putString("host", host);
        report.putString("package", getPackageName());
        report.putString("process", Application.getProcessName());
        report.putInt("uid", Process.myUid());
        report.putInt("pid", Process.myPid());
        report.putLong("born", Process.getStartElapsedRealtime());
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network before = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(before);
        if (before == null || caps == null) {
            complete("No default network");
            return;
        }
        report.putLong("network", before.getNetworkHandle());
        report.putBoolean("vpn", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        handler.postDelayed(() -> complete("DNS deadline exceeded"), 10_000);
        DnsResolver.getInstance().query(null, host, DnsResolver.TYPE_A,
                DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE,
                getMainExecutor(), cancel, new DnsResolver.Callback<List<InetAddress>>() {
                    public void onAnswer(List<InetAddress> answers, int rcode) {
                        ArrayList<String> ips = new ArrayList<>();
                        for (InetAddress ip : answers) ips.add(ip.getHostAddress());
                        report.putStringArrayList("answers", ips);
                        report.putInt("rcode", rcode);
                        if (!before.equals(cm.getActiveNetwork())) complete("Default network changed");
                        else complete(rcode == 0 && !ips.isEmpty() ? null : "No successful A answer");
                    }
                    public void onError(DnsResolver.DnsException e) { complete(e.toString()); }
                });
    }

    private void complete(String error) {
        if (done) return;
        done = true;
        handler.removeCallbacksAndMessages(null);
        cancel.cancel();
        if (error != null) report.putString("error", error);
        Log.i("VpnExclusionProbe", report.toString());
        ResultReceiver receiver = getIntent().getParcelableExtra("reply");
        if (receiver != null) receiver.send(error == null ? RESULT_OK : RESULT_CANCELED, report);
        finish();
    }
}
