package io.github.gonicdrive;

import android.content.Context;
import java.security.GeneralSecurityException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serial, process-wide cleanup; profile saves never scan disk or interrupt the player. */
final class CacheMaintenance {
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor();

    private CacheMaintenance() { }

    static void schedule(Context context) {
        Context application = context.getApplicationContext();
        DISK.execute(() -> {
            try {
                Set<String> retained = new ConfigStore(application).cacheNamespaces();
                LibraryRepository.get(application).retainNamespaces(retained);
                AudioCache.get(application).retainNamespaces(retained);
            } catch (GeneralSecurityException ignored) {
                // An unreadable configuration must never result in deleting other saved profiles.
            } catch (java.io.IOException | RuntimeException ignored) {
                // Cache maintenance is best effort. A failed cache must not prevent configuration saves.
            }
        });
    }
}
