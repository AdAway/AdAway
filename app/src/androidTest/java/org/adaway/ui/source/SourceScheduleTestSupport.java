package org.adaway.ui.source;

import android.content.Context;

import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;

public final class SourceScheduleTestSupport {
    private SourceScheduleTestSupport() {}

    public static void deleteScheduledSource(Context context, HostsSourceDao dao, HostsSource source) {
        dao.delete(source);
        SourceScheduleStore.clear(context, source.getUrl());
    }
}
