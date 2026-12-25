package app.nebula.client;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide controller for the native Luau/Roblox execution adapter. */
public final class NebulaRuntime {
    public enum State {
        LOADING,
        UNSUPPORTED,
        WAITING_FOR_ROBLOX,
        READY,
        ERROR
    }

    public static final class Status {
        public final State state;
        public final String robloxVersion;
        public final String detail;

        Status(State state, String robloxVersion, String detail) {
            this.state = state;
            this.robloxVersion = robloxVersion;
            this.detail = detail;
        }

        public boolean canExecute() {
            return state == State.READY;
        }
    }

    public static final class Result {
        public final boolean accepted;
        public final String message;
        public final int line;
        public final int column;

        Result(boolean accepted, String message, int line, int column) {
            this.accepted = accepted;
            this.message = message;
            this.line = line;
            this.column = column;
        }
    }

    public interface Callback {
        void onComplete(Result result);
    }

    public interface ConsoleListener {
        void onConsoleMessage(int level, String message);
    }

    private static final String TAG = "NebulaRuntime";
    private static NebulaRuntime instance;

    private final Context applicationContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<ConsoleListener> listeners = new CopyOnWriteArraySet<>();

    private volatile Status status =
            new Status(State.LOADING, "unknown", "Loading native runtime");
    private volatile boolean nativeLoaded;

    private NebulaRuntime(Context context) {
        applicationContext = context.getApplicationContext();
    }

    public static synchronized NebulaRuntime get(Context context) {
        if (instance == null) {
            instance = new NebulaRuntime(context);
        }
        return instance;
    }

    public void initialize() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                initializeOnWorker();
            }
        });
    }

    private void initializeOnWorker() {
        try {
            String version = readRobloxVersion();
            System.loadLibrary("nebula_runtime");
            nativeLoaded = true;

            int nativeState = nativeInitialize(
                    applicationContext.getPackageName(), version);
            updateState(nativeState, version, null);
        } catch (UnsatisfiedLinkError error) {
            Log.e(TAG, "Native runtime missing", error);
            status = new Status(
                    State.ERROR,
                    readRobloxVersion(),
                    "Native library could not be loaded: " + error.getMessage()
            );
        } catch (Throwable error) {
            Log.e(TAG, "Runtime initialization failed", error);
            status = new Status(
                    State.ERROR,
                    readRobloxVersion(),
                    safeMessage(error)
            );
        }
    }

    private String readRobloxVersion() {
        try {
            PackageInfo info = applicationContext.getPackageManager()
                    .getPackageInfo(applicationContext.getPackageName(), 0);
            return info.versionName == null ? "unknown" : info.versionName;
        } catch (Exception error) {
            return "unknown";
        }
    }

    private void updateState(int value, String version, String detail) {
        State state;
        switch (value) {
            case 1:
                state = State.WAITING_FOR_ROBLOX;
                break;
            case 2:
                state = State.READY;
                break;
            case 0:
                state = State.UNSUPPORTED;
                break;
            default:
                state = State.ERROR;
                break;
        }

        String description = detail;
        if (description == null) {
            switch (state) {
                case UNSUPPORTED:
                    description = "Unsupported Roblox build: " + version;
                    break;
                case WAITING_FOR_ROBLOX:
                    description = "Supported build; waiting for Roblox DataModel";
                    break;
                case READY:
                    description = "Roblox execution adapter attached";
                    break;
                default:
                    description = "Runtime error";
                    break;
            }
        }

        status = new Status(state, version, description);
    }

    public Status getStatus() {
        return status;
    }

    /**
     * Checks syntax with the actual native Luau compiler.
     * This does not claim that Roblox is attached.
     */
    public void checkSyntax(final String source, final Callback callback) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                Result result;
                try {
                    if (!nativeLoaded) {
                        result = new Result(
                                false, "Native runtime is not loaded", 0, 0);
                    } else {
                        String diagnostic = nativeCheckSyntax(source);
                        if (diagnostic == null || diagnostic.length() == 0) {
                            result = new Result(
                                    true, "Luau syntax is valid", 0, 0);
                        } else {
                            result = new Result(
                                    false, diagnostic, 0, 0);
                        }
                    }
                } catch (Throwable error) {
                    result = new Result(false, safeMessage(error), 0, 0);
                }
                deliver(callback, result);
            }
        });
    }

    /** Adds work to the serial native Roblox scheduler queue. */
    public void execute(
            final String scriptName,
            final String source,
            final boolean automatic,
            final Callback callback) {

        worker.execute(new Runnable() {
            @Override
            public void run() {
                Result result;
                try {
                    Status current = status;

                    if (!nativeLoaded) {
                        result = new Result(
                                false, "Native runtime is not loaded", 0, 0);
                    } else if (!current.canExecute()) {
                        result = new Result(
                                false,
                                "Not executed: " + current.detail,
                                0,
                                0
                        );
                    } else {
                        String diagnostic = nativeCheckSyntax(source);
                        if (diagnostic != null && diagnostic.length() > 0) {
                            result = new Result(
                                    false, diagnostic, 0, 0);
                        } else {
                            // Native code returns only after Roblox accepts the job.
                            // Completion/output subsequently arrives through callbacks.
                            long jobId = nativeQueueScript(
                                    scriptName,
                                    source,
                                    automatic
                            );

                            result = new Result(
                                    true,
                                    "Accepted by Roblox scheduler; job " + jobId,
                                    0,
                                    0
                            );
                        }
                    }
                } catch (Throwable error) {
                    result = new Result(false, safeMessage(error), 0, 0);
                }

                deliver(callback, result);
            }
        });
    }

    public void addConsoleListener(ConsoleListener listener) {
        listeners.add(listener);
    }

    public void removeConsoleListener(ConsoleListener listener) {
        listeners.remove(listener);
    }

    /** Called by native C++; not used to simulate output from the Java UI. */
    @SuppressWarnings("unused")
    private void onNativeConsole(final int level, final String message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (ConsoleListener listener : listeners) {
                    try {
                        listener.onConsoleMessage(level, message);
                    } catch (Throwable error) {
                        Log.w(TAG, "Console listener failed", error);
                    }
                }
            }
        });
    }

    /** Called by native code when adapter/DataModel state changes. */
    @SuppressWarnings("unused")
    private void onNativeState(int value, String detail) {
        updateState(value, readRobloxVersion(), detail);
    }

    private void deliver(final Callback callback, final Result result) {
        if (callback == null) return;
        main.post(new Runnable() {
            @Override
            public void run() {
                callback.onComplete(result);
            }
        });
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.trim().length() == 0
                ? error.getClass().getSimpleName()
                : message;
    }

    private native int nativeInitialize(String packageName, String version);
    private native String nativeCheckSyntax(String source);
    private native long nativeQueueScript(
            String chunkName, String source, boolean automatic);
}
