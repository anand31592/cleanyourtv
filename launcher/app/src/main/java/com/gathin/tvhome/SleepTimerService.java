package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Runs the timer in Xiaomi's own power menu (long-press Power). The menu, part of System UI, only saves the
 * choice in a system setting; the Xiaomi service that acted on it is missing on some debloated TVs. This service
 * watches that setting, shows the minutes left in a corner of the screen and puts the TV to sleep. It reads no screen content and filters no keys.
 *
 * Enable over adb (append to the list if other services are enabled):
 *   settings put secure enabled_accessibility_services com.gathin.tvhome/.SleepTimerService
 *   settings put secure accessibility_enabled 1
 * Optional, lets the menu show the minutes left:
 *   pm grant com.gathin.tvhome android.permission.WRITE_SECURE_SETTINGS
 */
public class SleepTimerService extends AccessibilityService {

    private static final String TAG = "SleepTimerService";
    /** Settings.System: the choice saved by the power menu, see SleepTimer.minutesFor. */
    private static final String MENU_CHOICE = "tv_device_sleep_timer_key";
    /** Settings.Global: end of the timer in epoch milliseconds, read by the menu to show the time left. */
    private static final String MENU_END_TIME = "tv_device_sleep_time";
    /** Time for the home screen to open, and the playing app to stop, before the TV sleeps. */
    private static final long HOME_DELAY_MS = 1500;
    private static final String PREF_END = "end_elapsed";
    private static final String PREF_BOOT = "boot_count";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable readChoice = this::readChoice;
    private final Runnable warn = () -> toast(getString(R.string.sleep_timer_warning));
    private final Runnable switchOff = this::switchOff;
    private final Runnable sleep = this::sleep;
    private final Runnable updateCountdown = this::updateCountdown;
    private boolean registered;
    /** End of the running timer on the elapsedRealtime clock, 0 when none runs. */
    private long endElapsed;
    private TextView countdown;

    // The menu writes 0 and then the new value on every OK, so picking the same time again also arrives here.
    // The short delay turns that pair into one update.
    private final ContentObserver observer = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            handler.removeCallbacks(readChoice);
            handler.postDelayed(readChoice, 300);
        }
    };

    // Switched off by hand: drop the timer, or it would turn the TV off again after the next start.
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            cancelTimer();
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        if (!registered) {
            getContentResolver().registerContentObserver(Settings.System.getUriFor(MENU_CHOICE), false, observer);
            registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            registered = true;
        }
        // Resume after the app was updated or killed. A saved menu choice alone never starts a timer.
        long left = SleepTimer.remainingMs(prefs().getLong(PREF_END, 0), prefs().getInt(PREF_BOOT, -1),
                SystemClock.elapsedRealtime(), bootCount());
        if (left > 0) schedule(left);
        else cancelTimer();
    }

    private void readChoice() {
        int minutes = SleepTimer.minutesFor(Settings.System.getInt(getContentResolver(), MENU_CHOICE, 0));
        if (minutes == 0) {
            // The TV also resets the setting itself when it wakes; only confirm when a timer really stopped.
            boolean wasRunning = endElapsed > 0;
            cancelTimer();
            if (wasRunning) toast(getString(R.string.sleep_timer_off));
            return;
        }
        schedule(minutes * SleepTimer.MINUTE_MS);
        toast(getString(R.string.sleep_timer_set, minutes));
    }

    private void schedule(long delayMs) {
        handler.removeCallbacks(warn);
        handler.removeCallbacks(switchOff);
        handler.removeCallbacks(sleep);
        handler.postDelayed(switchOff, delayMs);
        endElapsed = SystemClock.elapsedRealtime() + delayMs;
        if (delayMs > SleepTimer.MINUTE_MS) handler.postDelayed(warn, delayMs - SleepTimer.MINUTE_MS);
        prefs().edit().putLong(PREF_END, endElapsed)
                .putInt(PREF_BOOT, bootCount()).apply();
        publishEndTime(String.valueOf(System.currentTimeMillis() + delayMs));
        updateCountdown();
        Log.i(TAG, "sleep in " + delayMs / 1000 + " s");
    }

    private void cancelTimer() {
        handler.removeCallbacks(readChoice);
        handler.removeCallbacks(warn);
        handler.removeCallbacks(switchOff);
        handler.removeCallbacks(sleep);
        endElapsed = 0;
        hideCountdown();
        prefs().edit().clear().apply();
        publishEndTime("");
    }

    private void switchOff() {
        cancelTimer();
        // Like the TV's power button: go home first, so the playing app stops before the TV sleeps.
        performGlobalAction(GLOBAL_ACTION_HOME);
        handler.postDelayed(sleep, HOME_DELAY_MS);
    }

    private void sleep() {
        boolean ok = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        Log.i(TAG, "timer ended, sleep accepted: " + ok);
        if (!ok) toast(getString(R.string.sleep_timer_failed));
    }

    /** Shows the minutes left over every app and refreshes itself when the number changes. */
    private void updateCountdown() {
        handler.removeCallbacks(updateCountdown);
        long left = endElapsed - SystemClock.elapsedRealtime();
        if (endElapsed == 0 || left <= 0) return;
        if (countdown == null) showCountdown();
        int minutes = SleepTimer.minutesLeft(left);
        if (countdown != null) countdown.setText(getString(R.string.sleep_timer_left, minutes));
        handler.postDelayed(updateCountdown, left - (minutes - 1) * SleepTimer.MINUTE_MS);
    }

    private void showCountdown() {
        TextView view = (TextView) LayoutInflater.from(this).inflate(R.layout.overlay_sleep_timer, null);
        // The accessibility overlay type needs no extra permission. It takes no focus, keys or touches.
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.RIGHT;
        float dp = getResources().getDisplayMetrics().density;
        params.x = Math.round(24 * dp);
        params.y = Math.round(12 * dp);
        params.setTitle("SleepTimer");
        try {
            getSystemService(WindowManager.class).addView(view, params);
            countdown = view;
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot show the countdown", e); // the timer itself must keep running
        }
    }

    private void hideCountdown() {
        handler.removeCallbacks(updateCountdown);
        if (countdown == null) return;
        try {
            getSystemService(WindowManager.class).removeViewImmediate(countdown);
        } catch (RuntimeException e) {
            Log.w(TAG, "countdown already gone", e);
        }
        countdown = null;
    }

    private void publishEndTime(String value) {
        try {
            Settings.Global.putString(getContentResolver(), MENU_END_TIME, value);
        } catch (SecurityException e) {
            // Permission not granted: the timer still works, the menu just cannot show the minutes left.
            Log.w(TAG, "cannot publish the end time: WRITE_SECURE_SETTINGS not granted");
        }
    }

    private int bootCount() {
        return Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("sleep_timer", MODE_PRIVATE);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroy() {
        hideCountdown();
        handler.removeCallbacksAndMessages(null);
        if (registered) {
            getContentResolver().unregisterContentObserver(observer);
            unregisterReceiver(screenOff);
            registered = false;
        }
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
