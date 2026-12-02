package org.adaway.ui.prefs.exclusion;

import android.annotation.SuppressLint;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;

import org.adaway.R;
import org.adaway.databinding.VpnExcludedAppActivityBinding;
import org.adaway.helper.PreferenceHelper;
import org.adaway.helper.ThemeHelper;

import java.util.HashSet;
import java.util.Set;

/**
 * This activity is the activity to select excluded applications from VPN.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
public class PrefsVpnExcludedAppsActivity extends AppCompatActivity implements ExcludedAppController {
    private UserApp[] userApplications;
    private UserAppRecycleViewAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        /*
         * Create activity.
         */
        super.onCreate(savedInstanceState);
        ThemeHelper.applyTheme(this);
        VpnExcludedAppActivityBinding binding = VpnExcludedAppActivityBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayShowTitleEnabled(true);
            actionBar.setDisplayHomeAsUpEnabled(true);
        }
        /*
         * Configure recycler view.
         */
        // Get recycler view
        binding.vpnExcludedAppList.setHasFixedSize(true);
        // Defile recycler layout
        LinearLayoutManager linearLayoutManager = new LinearLayoutManager(this);
        binding.vpnExcludedAppList.setLayoutManager(linearLayoutManager);
        // Create recycler adapter
        this.userApplications = getUserApplications();
        if (this.userApplications.length == 0) {
            binding.vpnExcludedAppList.setVisibility(View.GONE);
            binding.vpnExcludedAppEmpty.setVisibility(View.VISIBLE);
        }
        this.adapter = new UserAppRecycleViewAdapter(this);
        binding.vpnExcludedAppList.setAdapter(this.adapter);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (this.userApplications.length == 0) {
            return false;
        }
        MenuInflater menuInflater = getMenuInflater();
        menuInflater.inflate(R.menu.vpn_excluded_app_menu, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        } else if (item.getItemId() == R.id.select_all) {
            excludeApplications(this.userApplications);
            this.adapter.notifyItemRangeChanged(0, this.adapter.getItemCount());
            return true;
        } else if (item.getItemId() == R.id.deselect_all) {
            includeApplications(this.userApplications);
            this.adapter.notifyItemRangeChanged(0, this.adapter.getItemCount());
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    @SuppressLint("QueryPermissionsNeeded")
    public UserApp[] getUserApplications() {
        if (this.userApplications == null) {
            PackageManager packageManager = getPackageManager();
            Set<String> excludedApps = PreferenceHelper.getVpnExcludedApps(this);

            this.userApplications = packageManager.getInstalledApplications(0).stream()
                    .filter(applicationInfo -> isSelectableUserApp(applicationInfo, getPackageName()))
                    .map(applicationInfo -> new UserApp(
                            packageManager.getApplicationLabel(applicationInfo),
                            applicationInfo.packageName,
                            packageManager.getApplicationIcon(applicationInfo),
                            excludedApps.contains(applicationInfo.packageName)
                    ))
                    .sorted()
                    .toArray(UserApp[]::new);
        }
        return this.userApplications;
    }

    static boolean isSelectableUserApp(ApplicationInfo app, String ownPackage) {
        return (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !ownPackage.equals(app.packageName);
    }

    @Override
    public void excludeApplications(UserApp... applications) {
        setExcluded(true, applications);
    }

    @Override
    public void includeApplications(UserApp... applications) {
        setExcluded(false, applications);
    }

    private void setExcluded(boolean excluded, UserApp[] applications) {
        // The picker cannot enumerate every saved package. Edit only the requested rows.
        Set<String> packages = new HashSet<>(PreferenceHelper.getVpnExcludedApps(this));
        for (UserApp application : applications) {
            application.excluded = excluded;
            String packageName = application.packageName.toString();
            if (excluded) {
                packages.add(packageName);
            } else {
                packages.remove(packageName);
            }
        }
        PreferenceHelper.setVpnExcludedApps(this, packages);
    }
}
