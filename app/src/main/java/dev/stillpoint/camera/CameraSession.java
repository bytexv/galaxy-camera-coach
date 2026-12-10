package dev.stillpoint.camera;

import android.Manifest;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import androidx.camera.core.DynamicRange;
import androidx.camera.core.ResolutionInfo;
import android.hardware.display.DisplayManager;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.Size;
import android.view.View;

import androidx.activity.ComponentActivity;
import androidx.annotation.NonNull;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCase;
import androidx.camera.core.UseCaseGroup;
import android.graphics.Matrix;
import android.view.Surface;
import androidx.annotation.OptIn;
import androidx.camera.camera2.interop.ExperimentalCamera2Interop;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.MediaStoreOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Main-thread camera controller. A single background worker samples the latest available frame. */
@OptIn(markerClass = ExperimentalCamera2Interop.class)
public final class CameraSession {
    public interface Listener {
        void onState(State state);
        void onCoach(Coach.Result result);
        void onSaved(Uri uri, boolean video);
        void onMessage(String message);
    }

    public static final class State implements Cloneable {
        public boolean ready, video, front, canSwitch, busy, recording, analysis, manualExposure, manualFocus;
        public int isoMin, isoMax;
        public long shutterMinNs, shutterMaxNs;
        public float captureAspect, focusMax, zoomMin = 1, zoomMax = 1, zoomRatio = 1;
        public Integer appliedIso;
        public Long appliedShutterNs;
        public Float appliedFocusDiopters;
        public String[] videoQualityOptions = { "Best" };
        public String videoQuality = "Best", captureSize = "";
        public String status = "Starting camera";
        private State snapshot() {
            try { return (State) super.clone(); }
            catch (CloneNotSupportedException impossible) { throw new AssertionError(impossible); }
        }
    }

    private final ComponentActivity host;
    private final PreviewView view;
    private final Listener listener;
    private final Executor main;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final State state = new State();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final DisplayManager display;
    private final Runnable geometry = this::geometryChanged;
    private final View.OnLayoutChangeListener layout = (v,l,t,r,b,ol,ot,orr,ob) -> {
        if (r-l != orr-ol || b-t != ob-ot) scheduleGeometry();
    };
    private final DisplayManager.DisplayListener displayChanges = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) { scheduleGeometry(); }
    };
    private final PowerManager.OnThermalStatusChangedListener thermal = this::heatChanged;

    private volatile PreviewAnalyzer.Projection projection;
    private final Runnable updateProjection = new Runnable() {
        @Override public void run() {
            if (closed || analysis == null || !host.getLifecycle().getCurrentState()
                    .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return;
            Matrix transform = view.getSensorToViewTransform();
            Matrix inverse = new Matrix();
            projection = transform != null && transform.invert(inverse)
                    ? new PreviewAnalyzer.Projection(inverse, view.getWidth(), view.getHeight()) : null;
            handler.postDelayed(this, 250);
        }
    };

    private ProcessCameraProvider provider;
    private Camera camera;
    private Preview preview;
    private ImageCapture still;
    private VideoCapture<Recorder> movie;
    private ImageAnalysis analysis;
    private PreviewAnalyzer analyzer;
    private Recording recording;
    private int boundWidth = -1, boundHeight = -1, boundRotation = -1;
    private volatile int generation, heat;
    private volatile boolean geometryPending, closed;
    private boolean initializing, opened, stopping, requested, manual, manualFocusing;
    private int proRequest, photoRequest, encoderRetry;
    private Runnable photoWatchdog;
    private final Runnable clearStaleCoach = () -> clearCoach();
    private void clearCoach() { if (!closed) listener.onCoach(null); }
    private float sensitivity = 0.5f;
    private boolean coaching = true;
    private boolean proApplying;
    private String preferredQuality = "Best";
    private String captureMode = "Auto";

    public CameraSession(ComponentActivity host, PreviewView view, Listener listener) {
        this.host = host;
        this.view = view;
        this.listener = listener;
        main = ContextCompat.getMainExecutor(host);
        power = host.getSystemService(PowerManager.class);
        display = host.getSystemService(DisplayManager.class);
        view.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        view.addOnLayoutChangeListener(layout);
        if (display != null) display.registerDisplayListener(displayChanges, handler);
        if (power != null) {
            heat = power.getCurrentThermalStatus();
            power.addThermalStatusListener(main, thermal);
        }
    }

    public void start() {
        if (closed || !granted(Manifest.permission.CAMERA)) return;
        requested = true;
        if (provider != null) {
            if (camera == null) scheduleGeometry();
            return;
        }
        if (initializing) return;
        initializing = true;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(host);
        future.addListener(() -> {
            initializing = false;
            if (closed) return;
            try {
                provider = future.get();
                boolean back = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA);
                boolean front = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA);
                state.canSwitch = back && front;
                state.front = !back && front;
                if (!back && !front) { status("No available camera"); return; }
                geometryChanged();
            } catch (Exception e) {
                status("Camera could not open");
                message("Check camera access in Android Settings, then try again.");
            }
        }, main);
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(host, permission) == PackageManager.PERMISSION_GRANTED;
    }

    public void refreshRotation() { scheduleGeometry(); }

    private void scheduleGeometry() {
        if (closed) return;
        handler.removeCallbacks(geometry);
        handler.post(geometry);
    }

    private void geometryChanged() {
        if (!requested || provider == null || closed || view.getDisplay() == null
                || view.getWidth() == 0 || view.getHeight() == 0) return;
        if (camera != null && boundRotation == rotation()) {
            if (boundWidth != view.getWidth() || boundHeight != view.getHeight()) {
                boundWidth = view.getWidth(); boundHeight = view.getHeight();
                handler.removeCallbacks(updateProjection);
                updateProjection.run();
                if (analyzer != null) analyzer.resetTracking(worker);
                listener.onCoach(null);
            }
            return;
        }
        if (state.busy) {
            geometryPending = true;
            listener.onCoach(null);
            return;
        }
        bind();
    }

    private void bind() {
        if (provider == null || state.busy || closed || view.getDisplay() == null) return;
        if (view.getWidth() == 0 || view.getHeight() == 0) return;
        releaseGraph();
        geometryPending = false;
        boundWidth = view.getWidth();
        boundHeight = view.getHeight();
        boundRotation = rotation();
        state.ready = false;
        state.captureSize = "";
        proApplying = false;
        state.analysis = false;
        state.zoomMin = state.zoomMax = state.zoomRatio = 1;
        state.manualExposure = state.manualFocus = false;
        manual = manualFocusing = false;
        state.appliedIso = null;
        state.appliedShutterNs = null;
        state.appliedFocusDiopters = null;
        listener.onCoach(null);
        status("Opening camera");
        CameraSelector selector = state.front ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA;

        // Reserve the original's stream first and never apply a coaching crop to it. Try alternatives
        // if a legacy camera cannot supply the combined capture, preview and analysis streams.
        boolean bound = false;
        for (int attempt = 0; attempt < 5 && !bound; attempt++) {
            boolean withAnalysis = coaching && (!state.video || encoderRetry == 0) && (attempt <= 1 || attempt == 3);
            boolean preferHigh = attempt <= 2;
            try {
                bindGraph(selector, preferHigh, withAnalysis, attempt == 0);
                bound = true;
            } catch (RuntimeException unavailable) {
                releaseGraph();
            }
        }
        if (!bound) {
            if (state.video) {
                state.video = false;
                message("Video is unavailable on this lens. Switched to photo.");
                bind();
                return;
            }
            status("Camera unavailable");
            message("Close other camera apps, or switch cameras and try again.");
            return;
        }
        observeCamera();
    }

    private int rotation() {
        switch (view.getDisplay().getRotation()) {
            case Surface.ROTATION_90: return Surface.ROTATION_90;
            case Surface.ROTATION_180: return Surface.ROTATION_180;
            case Surface.ROTATION_270: return Surface.ROTATION_270;
            default: return Surface.ROTATION_0;
        }
    }

    private void bindGraph(CameraSelector selector, boolean high, boolean withAnalysis, boolean reserve) {
        CameraInfo info = selector.filter(provider.getAvailableCameraInfos()).get(0);
        java.util.List<Quality> available = java.util.Collections.emptyList();
        try { available = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR); }
        catch (RuntimeException noVideo) { if (state.video) throw noVideo; }
        java.util.ArrayList<String> options = new java.util.ArrayList<>();
        options.add("Best");
        if (available.contains(Quality.FHD)) options.add("FHD");
        if (available.contains(Quality.HD)) options.add("HD");
        state.videoQualityOptions = options.toArray(new String[0]);
        state.videoQuality = options.contains(preferredQuality) ? preferredQuality : "Best";
        UseCase output;
        Size outputSize = null;
        if (state.video) {
            Quality selected = null;
            java.util.List<Quality> ordered = high
                    ? Arrays.asList(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
                    : Arrays.asList(Quality.FHD, Quality.HD, Quality.SD, Quality.UHD);
            for (Quality q : ordered) if (available.contains(q)) { selected = q; break; }
            if (state.videoQuality.equals("FHD")) selected = Quality.FHD;
            if (state.videoQuality.equals("HD")) selected = Quality.HD;
            if (encoderRetry >= 2) {
                // A profile may be advertised but its codec can reject actual input. Honor an
                // explicit profile until that profile has also failed with no analysis attached.
                for (Quality smaller : Arrays.asList(Quality.SD, Quality.HD, Quality.FHD))
                    if (available.contains(smaller)) { selected = smaller; break; }
                state.videoQuality = selected == Quality.SD ? "SD" : selected == Quality.HD ? "HD" : "FHD";
            }
            if (selected == null) throw new IllegalStateException("No SDR video profile");
            outputSize = QualitySelector.getResolution(info, selected);
            Recorder recorder = new Recorder.Builder().setQualitySelector(QualitySelector.from(selected)).build();
            VideoCapture.Builder<Recorder> builder = new VideoCapture.Builder<>(recorder);
            if (high && Recorder.getVideoCapabilities(info).isStabilizationSupported())
                builder.setVideoStabilizationEnabled(true);
            movie = builder.setTargetRotation(view.getDisplay().getRotation()).build();
            output = movie;
        } else {
            ResolutionSelector res = new ResolutionSelector.Builder()
                    .setAllowedResolutionMode(high ? ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
                            : ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build();
            still = new ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(98).setResolutionSelector(res).setTargetRotation(view.getDisplay().getRotation()).build();
            output = still;
        }
        if (reserve) provider.bindToLifecycle(host, selector, output);

        preview = new Preview.Builder().setTargetRotation(view.getDisplay().getRotation()).build();
        preview.setSurfaceProvider(view.getSurfaceProvider());
        UseCaseGroup.Builder group = new UseCaseGroup.Builder().addUseCase(preview);
        if (!reserve) group.addUseCase(output);
        if (withAnalysis) {
            ResolutionStrategy size = new ResolutionStrategy(new Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER);
            analysis = new ImageAnalysis.Builder().setResolutionSelector(new ResolutionSelector.Builder()
                            .setResolutionStrategy(size).build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetRotation(view.getDisplay().getRotation()).build();
            final int token = generation;
            analyzer = new PreviewAnalyzer(host, state.front, state.video, new PreviewAnalyzer.Sink() {
                public boolean active() { return token == generation && !geometryPending && !closed; }
                public int heat() { return heat; }
                public PreviewAnalyzer.Projection projection() { return projection; }
                public void result(Coach.Result result) {
                    main.execute(() -> {
                        if (!active() || heat >= 3 || !opened) return;
                        listener.onCoach(result);
                        handler.removeCallbacks(clearStaleCoach);
                        if (result != null) handler.postDelayed(clearStaleCoach, 1800);
                    });
                }
            });
            analyzer.setSensitivity(sensitivity, worker);
            analysis.setAnalyzer(worker, analyzer);
            group.addUseCase(analysis);
        }
        camera = provider.bindToLifecycle(host, selector, group.build());
        ResolutionInfo resolution = still == null ? null : still.getResolutionInfo();
        if (resolution != null) outputSize = resolution.getResolution();
        if (outputSize != null) {
            int turns = info.getSensorRotationDegrees(view.getDisplay().getRotation()) / 90;
            float ratio = (float)outputSize.getWidth() / outputSize.getHeight();
            state.captureAspect = turns % 2 == 0 ? ratio : 1f / ratio;
            state.captureSize = outputSize.getWidth() + " × " + outputSize.getHeight();
        }
        state.analysis = analysis != null && heat < 3;
        if (analysis != null) handler.post(updateProjection);
    }

    private void observeCamera() {
        final Camera bound = camera;
        ProControls.inspect(host, camera, state);
        camera.getCameraInfo().getZoomState().observe(host, z -> {
            if (closed || bound != camera || z == null) return;
            state.zoomMin = z.getMinZoomRatio();
            state.zoomMax = z.getMaxZoomRatio();
            state.zoomRatio = z.getZoomRatio();
            emit();
        });
        view.getPreviewStreamState().observe(host, stream -> {
            if (closed || camera != bound || stream != PreviewView.StreamState.STREAMING) return;
            // Some legacy providers coalesce close/open notifications when rebinding quickly.
            // A fresh streaming preview is positive evidence that the new graph is operating.
            opened = true;
            state.ready = true;
            if (!state.busy) idleStatus();
        });
        camera.getCameraInfo().getCameraState().observe(host, c -> {
            if (closed || bound != camera || c == null) return;
            if (c.getType() == CameraState.Type.OPEN && analysis != null) {
                handler.removeCallbacks(updateProjection);
                handler.post(updateProjection);
            }
            opened = c.getType() == CameraState.Type.OPEN || (c.getType() == CameraState.Type.OPENING
                    && view.getPreviewStreamState().getValue() == PreviewView.StreamState.STREAMING);
            state.ready = opened && c.getError() == null;
            if (!state.ready) listener.onCoach(null);
            if (state.busy) { emit(); return; }
            if (c.getError() != null) status("Camera interrupted");
            else if (state.ready) idleStatus();
            else status("Waiting for camera");
        });
    }

    private void releaseGraph() {
        handler.removeCallbacks(updateProjection);
        handler.removeCallbacks(clearStaleCoach);
        projection = null;
        generation++;
        opened = false;
        if (camera != null) {
            view.getPreviewStreamState().removeObservers(host);
            camera.getCameraInfo().getZoomState().removeObservers(host);
            camera.getCameraInfo().getCameraState().removeObservers(host);
            if (manual) {
                // Camera control instances may be reused by the provider across mode switches.
                try { ProControls.apply(camera, state, null, null, null); } catch (RuntimeException ignored) {}
            }
        }
        if (analysis != null) analysis.clearAnalyzer();
        if (analyzer != null) analyzer.close(worker);
        if (provider != null) {
            java.util.ArrayList<UseCase> bound = new java.util.ArrayList<>();
            if (preview != null) bound.add(preview);
            if (analysis != null) bound.add(analysis);
            if (still != null) bound.add(still);
            if (movie != null) bound.add(movie);
            if (!bound.isEmpty()) provider.unbind(bound.toArray(new UseCase[0]));
        }
        preview = null;
        analysis = null;
        analyzer = null;
        still = null;
        movie = null;
        camera = null;
    }

    private void heatChanged(int value) {
        if (closed) return;
        heat = value;
        state.analysis = analysis != null && heat < 3;
        if (!state.analysis) listener.onCoach(null);
        if (state.ready && !state.busy) idleStatus();
        else emit();
    }

    private void idleStatus() {
        if (!state.ready) status("Waiting for camera");
        else if (heat >= 3) status("Coach paused while cooling");
        else if (!coaching) status("Coaching off");
        else if (analysis == null) status("Coaching unavailable in this mode");
        else status("Ready");
    }
    private void status(String value) { state.status = value; emit(); }
    private void emit() { if (!closed) listener.onState(state.snapshot()); }
    private void message(String text) { if (!closed) listener.onMessage(text); }

    public void setVideoMode(boolean enabled) {
        if (state.busy || closed || enabled == state.video) return;
        encoderRetry = 0;
        state.video = enabled;
        bind();
    }
    public void switchLens() {
        if (state.busy || closed || !state.canSwitch) return;
        encoderRetry = 0;
        state.front = !state.front;
        bind();
    }
    public void setZoom(float ratio) {
        if (camera == null || !state.ready || !Float.isFinite(ratio) || ratio < state.zoomMin || ratio > state.zoomMax) return;
        final int token = generation;
        ListenableFuture<Void> f = camera.getCameraControl().setZoomRatio(ratio);
        f.addListener(() -> {
            try { f.get(); } catch (Exception e) { if (token == generation) message("Zoom is unavailable."); }
        }, main);
    }

    public void setVideoQuality(String quality) {
        if (closed || state.busy || quality == null
                || !Arrays.asList("Best", "FHD", "HD").contains(quality) || quality.equals(preferredQuality)) return;
        if (camera != null && !Arrays.asList(state.videoQualityOptions).contains(quality)) {
            message("This lens doesn't offer that video size."); return;
        }
        encoderRetry = 0;
        preferredQuality = quality;
        state.videoQuality = quality;
        if (state.video && camera != null) bind();
        else emit();
    }
    public void setCoachEnabled(boolean value) {
        if (closed || coaching == value || state.busy) return;
        coaching = value;
        if (camera != null) bind();
    }
    public void setCoachSensitivity(float value) {
        if (closed || !Float.isFinite(value)) return;
        sensitivity = Math.max(0, Math.min(1, value));
        if (analyzer != null) analyzer.setSensitivity(sensitivity, worker);
    }

    public void setPro(Integer iso, Long shutterNs, Float focusDiopters) {
        if (camera == null || !state.ready || state.busy) return;
        int token = generation, request = ++proRequest;
        try {
            ListenableFuture<Void> result = ProControls.apply(camera, state, iso, shutterNs, focusDiopters);
            proApplying = true;
            result.addListener(() -> {
                if (generation != token || proRequest != request || closed) return;
                proApplying = false;
                try {
                    result.get();
                    manual = iso != null || focusDiopters != null;
                    manualFocusing = focusDiopters != null;
                    state.appliedIso = iso;
                    state.appliedShutterNs = shutterNs;
                    state.appliedFocusDiopters = focusDiopters;
                    emit();
                } catch (Exception e) {
                    message("The camera rejected those Pro settings.");
                    if (iso != null || focusDiopters != null) resetPro();
                }
            }, main);
        } catch (IllegalArgumentException e) {
            proApplying = false;
            message(e.getMessage());
        } catch (RuntimeException e) {
            proApplying = false;
            message("This lens could not apply manual controls.");
        }
    }

    public void resetPro() { setPro(null, null, null); }

    public void focus(float xPx, float yPx) {
        if (camera == null || !state.ready || geometryPending || view.getWidth() == 0 || view.getHeight() == 0) return;
        float x = Math.max(0, Math.min(1, xPx / view.getWidth()));
        float y = Math.max(0, Math.min(1, yPx / view.getHeight()));
        if (analyzer != null) analyzer.pin(x, y, worker);
        if (manualFocusing) return;
        MeteringPoint point = view.getMeteringPointFactory().createPoint(xPx, yPx);
        FocusMeteringAction action = new FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build();
        try {
            if (camera.getCameraInfo().isFocusMeteringSupported(action))
                camera.getCameraControl().startFocusAndMetering(action);
        } catch (RuntimeException inactive) {
            message("Focus is unavailable while the camera reconnects.");
        }
    }

    public void takePhoto() { takePhoto("Original"); }

    public void takePhoto(String look) {
        if (!state.ready || state.video || state.busy || still == null) return;
        if (proApplying) { message("Allow the manual settings to settle."); return; }
        ContentValues values = values(false);
        ImageCapture.OutputFileOptions out = new ImageCapture.OutputFileOptions.Builder(host.getContentResolver(),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values).build();
        String mode = manual ? "Pro" : "Auto";
        state.busy = true;
        status("Saving photo");
        int request = ++photoRequest;
        // A disconnected vendor camera service can recover without completing its in-flight
        // JPEG. Unlock capture; a late successful callback still publishes the resulting URI.
        photoWatchdog = () -> {
            if (request != photoRequest || closed || !state.busy) return;
            photoRequest++;
            state.busy = false;
            message("The camera stopped responding. Check Gallery before taking another photo.");
            bind();
        };
        handler.postDelayed(photoWatchdog, 15000);
        try {
            still.takePicture(out, main, new ImageCapture.OnImageSavedCallback() {
                @Override public void onImageSaved(@NonNull ImageCapture.OutputFileResults r) {
                    Uri uri = r.getSavedUri();
                    if (uri != null) saved(uri, false, mode, look);
                    else message("The camera didn't return a photo location. Check Gallery.");
                    finishPhoto(request);
                }
                @Override public void onError(@NonNull ImageCaptureException e) {
                    if (request == photoRequest) message("Photo could not be saved. Check free storage and camera access.");
                    finishPhoto(request);
                }
            });
        } catch (RuntimeException e) {
            message("Photo capture could not start.");
            finishPhoto(request);
        }
    }

    private void finishPhoto(int request) {
        if (request != photoRequest) return;
        if (photoWatchdog != null) handler.removeCallbacks(photoWatchdog);
        finished();
    }

    private static ContentValues values(boolean video) {
        ContentValues v = new ContentValues();
        String name = "Stillpoint-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0,8);
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + (video ? ".mp4" : ".jpg"));
        v.put(MediaStore.MediaColumns.MIME_TYPE, video ? "video/mp4" : "image/jpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/Stillpoint");
        return v;
    }

    public void toggleRecording(boolean withAudio) {
        if (recording != null) { stopRecording(); return; }
        if (!state.ready || !state.video || state.busy || movie == null) return;
        if (proApplying) { message("Allow the manual settings to settle."); return; }
        state.busy = true;
        stopping = false;
        captureMode = manual ? "Pro" : "Auto";
        status("Starting recording");
        try {
            MediaStoreOutputOptions out = new MediaStoreOutputOptions.Builder(host.getContentResolver(),
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values(true)).build();
            PendingRecording pending = movie.getOutput().prepareRecording(host, out);
            if (withAudio && granted(Manifest.permission.RECORD_AUDIO)) {
                try { pending = pending.withAudioEnabled(); }
                catch (SecurityException | IllegalStateException unavailable) {
                    message("Microphone unavailable. Recording silently.");
                }
            }
            try {
                recording = pending.start(main, this::videoEvent);
            } catch (SecurityException revoked) {
                recording = movie.getOutput().prepareRecording(host, out).start(main, this::videoEvent);
                message("Microphone unavailable. Recording silently.");
            }
        } catch (RuntimeException unavailable) {
            message("Recording could not start. Check free storage and camera access.");
            finished();
        }
    }

    public void stopRecording() {
        if (recording == null || stopping) return;
        stopping = true;
        recording.stop();
        status("Finishing video");
    }

    private void videoEvent(VideoRecordEvent event) {
        if (event instanceof VideoRecordEvent.Start) {
            state.recording = !stopping;
            status(stopping ? "Finishing video" : "Recording");
        } else if (event instanceof VideoRecordEvent.Finalize) {
            VideoRecordEvent.Finalize end = (VideoRecordEvent.Finalize) event;
            Uri uri = end.getOutputResults().getOutputUri();
            recording = null;
            stopping = false;
            state.recording = false;
            boolean hasUri = uri != null && !Uri.EMPTY.equals(uri);
            if (hasUri && !end.hasError()) {
                saved(uri, true, captureMode, null);
                finished();
                return;
            }
            if (!hasUri) {
                boolean codecRejected = end.getError() == VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED
                        || end.getError() == VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR
                        || (end.getError() == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA && end.getCause() != null);
                if (codecRejected && encoderRetry < 2) {
                    encoderRetry = analysis != null ? 1 : 2;
                    finished();
                    if (!closed) {
                        bind();
                        message(encoderRetry == 1 ? "Encoder rejected this setup. Tap record to retry without coaching."
                                : "Encoder rejected this video size. Tap record to retry at " + state.captureSize + ".");
                    }
                } else {
                    message("No playable video was saved.");
                    finished();
                }
                return;
            }
            // CameraX may finalize useful footage when storage fills or the camera becomes inactive.
            String mode = captureMode;
            int error = end.getError();
            new Thread(() -> {
                boolean playable = hasVideoTrack(uri);
                main.execute(() -> {
                    if (playable) {
                        saved(uri, true, mode, null);
                        message("Recording ended early. The playable portion is in Gallery.");
                    } else {
                        message("Recording ended before a playable video could be verified.");
                    }
                    boolean rebuild = error == VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR;
                    finished();
                    if (rebuild && !closed && !state.busy) bind();
                });
            }, "Stillpoint-video-recovery").start();
        }
    }

    private boolean hasVideoTrack(Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(host, uri);
            String duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration != null && Long.parseLong(duration) > 0
                    && "yes".equalsIgnoreCase(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
        } catch (RuntimeException invalid) {
            return false;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private void saved(Uri uri, boolean video, String mode, String look) {
        android.content.SharedPreferences.Editor prefs = host.getApplicationContext()
                .getSharedPreferences("viewfinder", android.content.Context.MODE_PRIVATE).edit();
        prefs.putString(video ? "lastVideo" : "lastPhoto", uri.toString());
        if (!video) prefs.putString("lastLook", look == null ? "Original" : look);
        prefs.apply();
        Provenance.recordOriginal(host, uri, video, mode);
        if (!closed) listener.onSaved(uri, video);
    }

    private void finished() {
        state.busy = false;
        state.recording = false;
        if (closed) return;
        if (geometryPending) {
            geometryPending = false;
            bind();
        } else idleStatus();
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (photoWatchdog != null) handler.removeCallbacks(photoWatchdog);
        handler.removeCallbacks(geometry);
        view.removeOnLayoutChangeListener(layout);
        if (display != null) display.unregisterDisplayListener(displayChanges);
        if (power != null) power.removeThermalStatusListener(thermal);
        stopRecording();
        releaseGraph();
        worker.shutdown();
    }
}
