package org.adaway.ui.hosts;

import android.content.Context;
import android.content.SharedPreferences;

import org.adaway.db.dao.HostsSourceDao;
import org.adaway.model.source.FilterListsDirectoryApi;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs Discover's real bulk import against the fixture API; records the follow-up download. */
public final class DiscoverBulkUpdateRecorder implements FilterListsSubscribeAllWorker.Dependencies,
        AutoCloseable {
    private final HostsSourceDao sources;
    private final SharedPreferences cache;
    private final FilterListsDirectoryApi api;
    private final AtomicInteger updates = new AtomicInteger();

    public DiscoverBulkUpdateRecorder(HostsSourceDao sources, SharedPreferences cache,
            FilterListsDirectoryApi api) {
        this.sources = sources;
        this.cache = cache;
        this.api = api;
        FilterListsSubscribeAllWorker.setDependenciesForTest(this);
    }

    @Override public FilterListsSubscribeAllWorker.SubscribeAllRecorder createRecorder(Context context) {
        return FilterListsSubscribeAllWorker.SubscribeAllRecorder.create(sources);
    }

    @Override public FilterListsSubscribeAllWorker.DirectoryClient createDirectoryClient(Context context) {
        return new FilterListsSubscribeAllWorker.DirectoryClient() {
            @Override public List<FilterListsDirectoryApi.ListSummary> getLists() throws IOException {
                return api.getLists();
            }

            @Override public FilterListsDirectoryApi.ListDetails getListDetails(int id) throws IOException {
                return api.getListDetails(id);
            }
        };
    }

    @Override public SharedPreferences getCachePreferences(Context context) { return cache; }
    @Override public void enqueueUpdateNow(Context context) { updates.incrementAndGet(); }
    public int updateCount() { return updates.get(); }

    @Override public void close() {
        FilterListsSubscribeAllWorker.resetDependenciesForTest();
    }
}
