package dev.stillpoint.camera;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;

import androidx.camera.camera2.interop.Camera2CameraControl;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.camera2.interop.CaptureRequestOptions;
import androidx.camera.camera2.interop.ExperimentalCamera2Interop;
import androidx.camera.core.Camera;

import com.google.common.util.concurrent.ListenableFuture;
import java.util.List;

@ExperimentalCamera2Interop
final class ProControls {
    static void inspect(Context context, Camera camera, CameraSession.State state) {
        state.manualExposure = false;
        state.manualFocus = false;
        state.isoMin = state.isoMax = 0;
        state.shutterMinNs = state.shutterMaxNs = 0;
        state.focusMax = 0;
        try {
            String id = Camera2CameraInfo.from(camera.getCameraInfo()).getCameraId();
            CameraCharacteristics c = context.getSystemService(CameraManager.class).getCameraCharacteristics(id);
            List<CaptureRequest.Key<?>> keys = c.getAvailableCaptureRequestKeys();
            int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            Range<Integer> iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            Range<Long> shutter = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            int[] ae = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES);
            if (contains(caps, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                    && contains(ae, CaptureRequest.CONTROL_AE_MODE_OFF)
                    && keys.contains(CaptureRequest.CONTROL_AE_MODE)
                    && keys.contains(CaptureRequest.SENSOR_SENSITIVITY)
                    && keys.contains(CaptureRequest.SENSOR_EXPOSURE_TIME) && iso != null && shutter != null) {
                state.isoMin = iso.getLower();
                state.isoMax = iso.getUpper();
                state.shutterMinNs = shutter.getLower();
                // Bound exposure time so manual preview remains usable and video can sustain 30 fps.
                state.shutterMaxNs = Math.min(shutter.getUpper(), state.video ? 33_333_333L : 250_000_000L);
                state.manualExposure = state.isoMin > 0 && state.isoMax >= state.isoMin
                        && state.shutterMinNs > 0 && state.shutterMaxNs >= state.shutterMinNs;
            }
            int[] af = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            Float focus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            if (focus != null && focus > 0 && contains(af, CaptureRequest.CONTROL_AF_MODE_OFF)
                    && keys.contains(CaptureRequest.CONTROL_AF_MODE) && keys.contains(CaptureRequest.LENS_FOCUS_DISTANCE)) {
                state.manualFocus = true;
                state.focusMax = focus;
            }
        } catch (Exception ignored) {
            // Legacy or restricted providers can still use stock CameraX 3A.
        }
    }

    private static boolean contains(int[] values, int what) {
        if (values != null) for (int value : values) if (value == what) return true;
        return false;
    }

    static ListenableFuture<Void> apply(Camera camera, CameraSession.State caps,
                                        Integer iso, Long shutter, Float focus) {
        if ((iso == null) != (shutter == null)) throw new IllegalArgumentException("Choose ISO and shutter together.");
        CaptureRequestOptions.Builder options = new CaptureRequestOptions.Builder();
        if (iso != null) {
            if (!caps.manualExposure || iso < caps.isoMin || iso > caps.isoMax
                    || shutter < caps.shutterMinNs || shutter > caps.shutterMaxNs) {
                throw new IllegalArgumentException("This lens cannot apply that exposure.");
            }
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
            options.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso);
            options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter);
        }
        if (focus != null) {
            if (!caps.manualFocus || !Float.isFinite(focus) || focus < 0 || focus > caps.focusMax)
                throw new IllegalArgumentException("This lens cannot apply that focus distance.");
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focus);
        }
        Camera2CameraControl ctrl = Camera2CameraControl.from(camera.getCameraControl());
        return iso == null && focus == null ? ctrl.clearCaptureRequestOptions()
                : ctrl.setCaptureRequestOptions(options.build());
    }
}
