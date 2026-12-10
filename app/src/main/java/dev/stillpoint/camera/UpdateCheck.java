package dev.stillpoint.camera;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/** Foreground settings controller. Its main-thread clients share one in-flight request. */
final class UpdateCheck {
    enum Status { IDLE, CHECKING, CURRENT, AVAILABLE, UNAVAILABLE }

    static final class State {
        final Status status;
        final String version;
        final String releaseUrl;

        private State(Status status, String version, String releaseUrl) {
            this.status = status;
            this.version = version;
            this.releaseUrl = releaseUrl;
        }

        private static State of(Status status) { return new State(status, "", ""); }
        private static State available(String version) {
            return new State(Status.AVAILABLE, version, UpdateRelease.page(version));
        }
    }

    interface Fetcher { UpdateRelease fetch(UpdateTransport.Request request) throws IOException; }

    private static Session process;
    private final Session session;
    private final Runnable changed;
    private boolean closed;

    UpdateCheck(Context context, Runnable changed) {
        this(processSession(context.getApplicationContext()), changed);
    }

    UpdateCheck(Session session, Runnable changed) {
        this.session = session;
        this.changed = changed;
        session.listeners.add(this);
    }

    private static synchronized Session processSession(Context app) {
        if (process == null) {
            String installed = "";
            try {
                installed = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
            } catch (PackageManager.NameNotFoundException ignored) {
                // An unknown installed version cannot produce a newer-version announcement.
            }
            SharedPreferences settings = app.getSharedPreferences("release_updates", Context.MODE_PRIVATE);
            Handler handler = new Handler(Looper.getMainLooper());
            process = new Session(settings, installed, new UpdateTransport()::fetch,
                    task -> new Thread(task, "Stillpoint-release-check").start(),
                    handler::post, System::currentTimeMillis);
        }
        return process;
    }

    State snapshot() { return session.state; }
    boolean automatic() { return session.automatic(); }
    void setAutomatic(boolean enabled) { if (!closed) session.setAutomatic(enabled); }
    void checkIfDue() { if (!closed) session.start(true); }
    void checkNow() { if (!closed) session.start(false); }

    void close() {
        closed = true;
        session.listeners.remove(this);
    }

    /** All methods except fetch() run on the application main thread. No timers or services. */
    static final class Session {
        private final SharedPreferences settings;
        private final String installed;
        private final Fetcher fetcher;
        private final Executor worker, main;
        private final LongSupplier clock;
        private final List<UpdateCheck> listeners = new ArrayList<>();
        private State state;
        private UpdateTransport.Request active;
        private boolean manualPending, manualClaimed;
        private long latestAttempt;

        Session(SharedPreferences settings, String installed, Fetcher fetcher,
                Executor worker, Executor main, LongSupplier clock) {
            this.settings = settings;
            this.installed = installed;
            this.fetcher = fetcher;
            this.worker = worker;
            this.main = main;
            this.clock = clock;
            latestAttempt = settings.getLong("last_attempt", 0);
            state = remembered();
        }

        private State remembered() {
            String version = settings.getString("available_version", "");
            try {
                if (UpdateRelease.compare(version, installed) > 0) return State.available(version);
            } catch (IllegalArgumentException ignored) {
                // Empty, malformed or obsolete local metadata cannot create a release link.
            }
            return State.of(Status.IDLE);
        }

        private boolean automatic() { return settings.getBoolean("automatic", false); }

        private void setAutomatic(boolean enabled) {
            if (automatic() == enabled) return;
            settings.edit().putBoolean("automatic", enabled).apply();
            if (!enabled && active != null && active.automatic && !manualClaimed) {
                active.canceled = true;
                state = remembered();
            }
            emit();
        }

        private void start(boolean auto) {
            long now = clock.getAsLong();
            if (auto && (!automatic() || !UpdateRelease.due(now, latestAttempt))) return;
            if (active != null) {
                if (!auto) {
                    if (active.canceled) manualPending = true;
                    else manualClaimed = true;
                }
                return;
            }
            UpdateTransport.Request request = new UpdateTransport.Request(auto);
            active = request;
            manualClaimed = !auto;
            latestAttempt = Math.max(latestAttempt, now);
            long attempt = latestAttempt;
            state = State.of(Status.CHECKING);
            emit();
            worker.execute(() -> fetch(request, attempt));
        }

        private void fetch(UpdateTransport.Request request, long attempt) {
            State next;
            try {
                request.ensureActive();
                // Commit the interval before an automatic request may leave the device.
                boolean recorded = settings.edit().putLong("last_attempt", attempt).commit();
                if (!recorded && request.automatic) throw new IOException("Check interval unavailable");
                request.ensureActive();
                UpdateRelease release = fetcher.fetch(request);
                next = UpdateRelease.compare(release.version, installed) > 0
                        ? State.available(release.version) : State.of(Status.CURRENT);
            } catch (IOException | RuntimeException unavailable) {
                next = State.of(Status.UNAVAILABLE);
            }
            State outcome = next;
            main.execute(() -> finish(request, outcome));
        }

        private void finish(UpdateTransport.Request request, State outcome) {
            if (active != request) return;
            active = null;
            if (request.canceled) {
                // When the task was canceled before a durable attempt, the daily slot is free.
                latestAttempt = settings.getLong("last_attempt", 0);
            } else {
                state = outcome;
                if (outcome.status == Status.AVAILABLE) {
                    settings.edit().putString("available_version", outcome.version).apply();
                } else if (outcome.status == Status.CURRENT) {
                    settings.edit().remove("available_version").apply();
                }
            }
            if (manualPending) {
                manualPending = false;
                start(false);
            } else {
                emit();
            }
        }

        private void emit() {
            for (UpdateCheck client : new ArrayList<>(listeners)) {
                if (!client.closed) client.changed.run();
            }
        }
    }
}
