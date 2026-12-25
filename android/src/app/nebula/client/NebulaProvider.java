package app.nebula.client;

import android.app.Activity;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts Nebula inside Roblox's own process.
 * No separate companion application or fake Roblox launcher is used.
 */
public final class NebulaProvider extends ContentProvider {
    private static final String TAG = "Nebula";
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    @Override
    public boolean onCreate() {
        try {
            Context context = getContext();
            if (context == null || !STARTED.compareAndSet(false, true)) {
                return true;
            }

            Context applicationContext = context.getApplicationContext();
            if (!(applicationContext instanceof Application)) {
                STARTED.set(false);
                return true;
            }

            final Application application = (Application) applicationContext;
            final Handler main = new Handler(Looper.getMainLooper());

            application.registerActivityLifecycleCallbacks(
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityResumed(final Activity activity) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (!activity.isFinishing()
                                            && !activity.isDestroyed()) {
                                        NebulaOverlay.attach(activity);
                                    }
                                } catch (Throwable error) {
                                    Log.e(TAG, "Unable to attach overlay", error);
                                }
                            }
                        });
                    }

                    @Override
                    public void onActivityDestroyed(Activity activity) {
                        try {
                            NebulaOverlay.detach(activity);
                        } catch (Throwable error) {
                            Log.e(TAG, "Unable to detach overlay", error);
                        }
                    }

                    @Override public void onActivityCreated(
                            Activity activity, android.os.Bundle state) {}
                    @Override public void onActivityStarted(Activity activity) {}
                    @Override public void onActivityPaused(Activity activity) {}
                    @Override public void onActivityStopped(Activity activity) {}
                    @Override public void onActivitySaveInstanceState(
                            Activity activity, android.os.Bundle state) {}
                }
            );
        } catch (Throwable error) {
            // Never prevent Roblox from starting because the overlay failed.
            STARTED.set(false);
            Log.e(TAG, "Nebula initialization failed", error);
        }
        return true;
    }

    @Override public Cursor query(
            Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override public String getType(Uri uri) {
        return null;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override public int delete(
            Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override public int update(
            Uri uri, ContentValues values, String selection,
            String[] selectionArgs) {
        return 0;
    }
}
