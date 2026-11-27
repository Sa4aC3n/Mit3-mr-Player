package com.omniplayer.app;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Phase 3: Smart Sensory & Zero-Touch Control for Mit3'mr Player.
 * 1. Flip-to-Pause: Uses the device accelerometer to detect when the phone transitions
 *    from face-up/upright to lying flat face-down on a surface (z < -8.0 m/s^2, |x| < 3.2, |y| < 3.2
 *    sustained for >= 350ms), triggering an automatic pause.
 * 2. Pocket Guard: Uses the proximity sensor to detect when the screen is covered in a pocket
 *    during active playback, automatically locking touch controls to prevent accidental taps.
 */
public final class SmartSensorManager implements SensorEventListener {

    public interface Listener {
        void onFlipToPauseTriggered();
        void onPocketGuardChanged(boolean covered);
    }

    private final SensorManager sensorManager;
    private final Sensor accelerometer;
    private final Sensor proximity;
    private final Listener listener;

    private boolean flipToPauseEnabled = false;
    private boolean pocketGuardEnabled = false;
    private boolean registered = false;

    // Flip-to-Pause state machine
    private boolean wasFaceUp = false;
    private long faceDownSinceMs = -1;
    private long lastFlipTriggerMs = -10000;

    // Pocket Guard state
    private boolean currentlyCovered = false;

    public SmartSensorManager(Context context, Listener listener) {
        this.listener = listener;
        if (context != null) {
            this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
            this.accelerometer = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
            this.proximity = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY) : null;
        } else {
            this.sensorManager = null;
            this.accelerometer = null;
            this.proximity = null;
        }
    }

    public boolean hasAccelerometer() { return accelerometer != null; }
    public boolean hasProximitySensor() { return proximity != null; }
    public boolean isFlipToPauseEnabled() { return flipToPauseEnabled; }
    public boolean isPocketGuardEnabled() { return pocketGuardEnabled; }

    public void configure(boolean flipToPause, boolean pocketGuard) {
        this.flipToPauseEnabled = flipToPause;
        this.pocketGuardEnabled = pocketGuard;
        if (!flipToPause) {
            wasFaceUp = false;
            faceDownSinceMs = -1;
        }
        if (!pocketGuard && currentlyCovered) {
            currentlyCovered = false;
            if (listener != null) listener.onPocketGuardChanged(false);
        }
        syncRegistration();
    }

    private void syncRegistration() {
        if (sensorManager == null) return;
        if (registered) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
            registered = false;
        }
        if (flipToPauseEnabled && accelerometer != null) {
            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_NORMAL);
            registered = true;
        }
        if (pocketGuardEnabled && proximity != null) {
            sensorManager.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL);
            registered = true;
        }
    }

    public void release() {
        if (sensorManager != null && registered) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
            registered = false;
        }
    }

    /**
     * Pure deterministic evaluator for Flip-to-Pause accelerometer vectors (testable in JUnit).
     * Returns true when a valid face-up -> sustained flat face-down transition completes.
     */
    public boolean evaluateAccelerometer(float x, float y, float z, long nowMs) {
        if (!flipToPauseEnabled) return false;

        // Phone is upright or face-up
        if (z > 3.2f) {
            wasFaceUp = true;
            faceDownSinceMs = -1;
            return false;
        }

        // Phone is lying flat face-down
        boolean flatFaceDown = z < -8.0f && Math.abs(x) < 3.2f && Math.abs(y) < 3.2f;
        if (wasFaceUp && flatFaceDown) {
            if (faceDownSinceMs < 0) {
                faceDownSinceMs = nowMs;
            } else if (nowMs - faceDownSinceMs >= 320 && nowMs - lastFlipTriggerMs >= 1500) {
                wasFaceUp = false;
                faceDownSinceMs = -1;
                lastFlipTriggerMs = nowMs;
                return true;
            }
        } else if (!flatFaceDown) {
            faceDownSinceMs = -1;
        }
        return false;
    }

    /**
     * Pure deterministic evaluator for Pocket Guard proximity readings (testable in JUnit).
     */
    public boolean evaluateProximity(float distanceCm, float maxRangeCm) {
        if (!pocketGuardEnabled) return false;
        float threshold = Math.min(3.0f, maxRangeCm > 0 ? maxRangeCm : 5.0f);
        return distanceCm >= 0f && distanceCm < threshold;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.sensor == null) return;
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER && event.values.length >= 3) {
            long now = System.currentTimeMillis();
            if (evaluateAccelerometer(event.values[0], event.values[1], event.values[2], now)) {
                if (listener != null) listener.onFlipToPauseTriggered();
            }
        } else if (type == Sensor.TYPE_PROXIMITY && event.values.length >= 1) {
            boolean covered = evaluateProximity(event.values[0], event.sensor.getMaximumRange());
            if (covered != currentlyCovered) {
                currentlyCovered = covered;
                if (listener != null) listener.onPocketGuardChanged(covered);
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
