package org.adaway.ui.source;

import static android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
import static android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION;
import static org.adaway.db.entity.SourceType.FILE;

import android.content.ContentResolver;
import android.net.Uri;

import androidx.annotation.Nullable;

import org.adaway.db.entity.HostsSource;

import timber.log.Timber;

/** Keeps a newly acquired read grant only if the source's database write commits. */
final class SourceDocumentAccess implements AutoCloseable {
    private final ContentResolver resolver;
    @Nullable private final Uri file;
    private boolean acquired;

    SourceDocumentAccess(ContentResolver resolver, HostsSource source) {
        this.resolver = resolver;
        this.file = source.getType() == FILE ? Uri.parse(source.getUrl()) : null;
    }

    static boolean canSelect(ContentResolver resolver, Uri file, int resultFlags) {
        int required = FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
        return (resultFlags & required) == required || hasPersistedRead(resolver, file);
    }

    private static boolean hasPersistedRead(ContentResolver resolver, Uri file) {
        return resolver.getPersistedUriPermissions().stream()
                .anyMatch(grant -> grant.isReadPermission() && file.equals(grant.getUri()));
    }

    boolean retainForSave() {
        if (file == null || hasPersistedRead(resolver, file)) return true;
        try {
            resolver.takePersistableUriPermission(file, FLAG_GRANT_READ_URI_PERMISSION);
            acquired = true;
            return true;
        } catch (SecurityException denied) {
            return false;
        }
    }

    void committed() {
        acquired = false;
    }

    @Override public void close() {
        if (!acquired) return;
        try {
            resolver.releasePersistableUriPermission(file, FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException alreadyRevoked) {
            Timber.d("Document read permission no longer held after a failed save");
        }
    }
}
