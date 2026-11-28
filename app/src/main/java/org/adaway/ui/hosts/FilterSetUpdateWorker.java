package org.adaway.ui.hosts;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.adaway.AdAwayApplication;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.error.HostErrorException;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.ui.source.SourceScheduleStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import timber.log.Timber;

/**
 * Periodic worker that updates sources for scheduled filter sets.
 */
public class FilterSetUpdateWorker extends Worker {
    public static final String PROGRESS_DONE = "done";
    public static final String PROGRESS_TOTAL = "total";
    public static final String PROGRESS_CURRENT = "current";
    public FilterSetUpdateWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        long now = System.currentTimeMillis();

        AdAwayApplication app = (AdAwayApplication) context;
        SourceModel sourceModel = app.getSourceModel();
        AdBlockModel adBlockModel = app.getAdBlockModel();
        HostsSourceDao dao = AppDatabase.getInstance(context).hostsSourceDao();

        // Determine which schedules are due. Source and filter-set schedules update only their
        // scoped sources; the global schedule is the only path that updates all enabled sources.
        List<FilterSetStore.DueSet> dueSets = FilterSetStore.dueSets(context, now);
        List<String> dueSetNames = new ArrayList<>(dueSets.size());
        Set<String> dueSourceUrls = new LinkedHashSet<>();
        for (FilterSetStore.DueSet set : dueSets) {
            dueSetNames.add(set.name());
            dueSourceUrls.addAll(set.urls());
        }

        List<SourceScheduleStore.DueSchedule> dueIndividualSchedules = new ArrayList<>();
        Map<String, HostsSource> enabledSourcesByUrl = new LinkedHashMap<>();
        for (HostsSource src : dao.getAll()) {
            if (src.getId() == HostsSource.USER_SOURCE_ID) continue;
            if (!src.isEnabled()) continue;
            String url = src.getUrl();
            enabledSourcesByUrl.put(url, src);
            SourceScheduleStore.DueSchedule schedule = SourceScheduleStore.due(context, url, now);
            if (schedule != null) {
                dueIndividualSchedules.add(schedule);
                dueSourceUrls.add(url);
            }
        }

        // Global schedule (default daily, configurable)
        FilterSetStore.ScheduleSnapshot global = FilterSetStore.dueGlobal(context, now);
        boolean globalScheduleDue = global != null;

        if (!globalScheduleDue && dueSetNames.isEmpty() && dueSourceUrls.isEmpty()) {
            return Result.success();
        }

        Map<String, HostsSource> dueSourcesByUrl = new LinkedHashMap<>();
        for (String url : dueSourceUrls) {
            HostsSource source = enabledSourcesByUrl.get(url);
            if (source != null) {
                dueSourcesByUrl.put(url, source);
            }
        }
        // Worker-level progress (the per-source percent is handled by SourceModel.getProgress()).
        setProgressAsync(progressData(0, globalScheduleDue
                ? "Updating all enabled sources"
                : "Updating scheduled sources"));

        Timber.i("Scheduled update due (global=%b, sets=%d, sources=%d)",
                globalScheduleDue, dueSetNames.size(), dueSourcesByUrl.size());
        try (SourceOperationCoordinator.Lease ignored = app.getSourceOperations().acquire()) {
            // Set scheduler task name for UI display
            String taskName = dueSetNames.isEmpty() ? "Scheduled Update" : String.join(", ", dueSetNames);
            sourceModel.setSchedulerTaskName(taskName);
            if (globalScheduleDue) {
                // Global schedule intentionally updates all enabled sources with adaptive batching.
                if (!sourceModel.checkAndRetrieveHostsSources()) {
                    return Result.failure();
                }
            } else {
                List<Integer> dueSourceIds = new ArrayList<>(dueSourcesByUrl.size());
                for (HostsSource source : dueSourcesByUrl.values()) {
                    if (isStopped()) {
                        return Result.failure();
                    }
                    setProgressAsync(progressData(0, source.getLabel()));
                    dueSourceIds.add(source.getId());
                }
                sourceModel.retrieveHostsSources(dueSourceIds);
            }
            // Constraints can be lost during retrieval. Leave the schedules due for the next run.
            if (isStopped()) {
                return Result.retry();
            }
            adBlockModel.applyAfterBackgroundRefresh();
        } catch (HostErrorException e) {
            Timber.w(e, "Failed scheduled source update");
            return Result.retry();
        }

        // Mark schedules as run (even if no actual online update occurred, we ran as scheduled).
        for (FilterSetStore.DueSet set : dueSets) {
            FilterSetStore.completeDueSet(context, set, now);
        }
        for (SourceScheduleStore.DueSchedule schedule : dueIndividualSchedules) {
            SourceScheduleStore.complete(context, schedule, now);
        }

        if (globalScheduleDue) {
            FilterSetStore.completeGlobal(context, global, now);
        }

        setProgressAsync(progressData(1, "Done"));

        return Result.success();
    }

    static Data progressData(int done, @NonNull String current) {
        return new Data.Builder()
                .putInt(PROGRESS_DONE, done)
                .putInt(PROGRESS_TOTAL, 1)
                .putString(PROGRESS_CURRENT, current)
                .build();
    }
}


