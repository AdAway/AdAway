package org.adaway.ui.hosts;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Impact summary for applying a saved filter profile to the currently available sources.
 */
public final class FilterProfileDiff {
    private final Set<String> enable;
    private final Set<String> disable;
    private final Set<String> keepEnabled;
    private final Set<String> missing;

    private FilterProfileDiff(Set<String> enable, Set<String> disable, Set<String> keepEnabled,
            Set<String> missing) {
        this.enable = enable;
        this.disable = disable;
        this.keepEnabled = keepEnabled;
        this.missing = missing;
    }

    @NonNull
    public static FilterProfileDiff resolve(@Nullable Set<String> currentEnabledUrls,
            @Nullable Set<String> targetProfileUrls, @Nullable Set<String> availableUrls) {
        Set<String> current = copyOf(currentEnabledUrls);
        Set<String> target = copyOf(targetProfileUrls);
        Set<String> available = copyOf(availableUrls);

        Set<String> enable = new HashSet<>();
        Set<String> disable = new HashSet<>();
        Set<String> keepEnabled = new HashSet<>();
        for (String url : available) {
            boolean enabled = current.contains(url);
            boolean targetEnabled = target.contains(url);
            if (!enabled && targetEnabled) {
                enable.add(url);
            } else if (enabled && !targetEnabled) {
                disable.add(url);
            } else if (enabled) {
                keepEnabled.add(url);
            }
        }

        Set<String> missing = new HashSet<>(target);
        missing.removeAll(available);
        return new FilterProfileDiff(enable, disable, keepEnabled, missing);
    }

    boolean hasSameImpact(FilterProfileDiff other) {
        return enable.equals(other.enable) && disable.equals(other.disable)
                && keepEnabled.equals(other.keepEnabled) && missing.equals(other.missing);
    }

    public int getEnableCount() {
        return enable.size();
    }

    public int getDisableCount() {
        return disable.size();
    }

    public int getUnchangedCount() {
        return keepEnabled.size();
    }

    public int getKeepEnabledCount() {
        return keepEnabled.size();
    }

    public int getMissingCount() {
        return missing.size();
    }

    public boolean isEmptyProfile() {
        return enable.isEmpty() && keepEnabled.isEmpty() && missing.isEmpty();
    }

    public boolean isMissingOnlyProfile() {
        return !missing.isEmpty() && enable.isEmpty() && keepEnabled.isEmpty();
    }

    public boolean hasChanges() {
        return !enable.isEmpty() || !disable.isEmpty();
    }

    public boolean weakensProtection() {
        return !disable.isEmpty();
    }

    public boolean disablesAllEnabledSources() {
        return !disable.isEmpty() && enable.isEmpty() && keepEnabled.isEmpty();
    }

    @NonNull
    private static Set<String> copyOf(@Nullable Set<String> urls) {
        return urls == null ? Collections.emptySet() : new HashSet<>(urls);
    }
}
