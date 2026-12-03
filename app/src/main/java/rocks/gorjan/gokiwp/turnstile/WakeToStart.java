package rocks.gorjan.gokiwp.turnstile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.UserManager;
import android.util.Log;
import android.view.Display;

import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Tune the stock visual animator only for a swipe unlock that reveals WP Start. */
final class WakeToStart {
    private static final String TAG = "WPWake";
    private static final ComponentName START = new ComponentName(WpStatusBar.HOME,
            "rocks.gorjan.gokixp.MainActivity");

    static void install(ClassLoader loader) {
        try {
            Class<?> start = loader.loadClass("com.oplus.keyguard.OplusKeyguardUnlockAnimationControllerExImpl$onSurfaceBehindEntryAnimationStart$2");
            XposedBridge.hookMethod(start.getDeclaredMethod("run"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    // Variant 1 starts the already-selected surface entry animation on its animation thread.
                    try {
                        if (XposedHelpers.getIntField(p.thisObject, "$r8$classId") != 1) return;
                        Object controller = XposedHelpers.getObjectField(p.thisObject, "$keyguardUnlockAnimationController");
                        Context context = (Context) XposedHelpers.getObjectField(controller, "context");
                        Object[] surfaces = (Object[]) XposedHelpers.getObjectField(controller, "surfacesBehind");
                        if (surfaces == null || surfaces.length != 1) return;
                        if (!revealsStart(context, surfaces[0])) return;
                        ValueAnimator animator = (ValueAnimator) XposedHelpers.callMethod(controller, "getSurfaceBehindEntryAnimator");
                        if (!animator.isStarted()) shorten(animator);
                    } catch (RuntimeException | LinkageError e) {
                        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Could not identify the desktop animation", e);
                    }
                }
            });
        } catch (ReflectiveOperationException e) { XposedBridge.log(e); }
    }

    private static boolean revealsStart(Context context, Object surface) {
        if (surface == null) return false;
        ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo)
                XposedHelpers.getObjectField(surface, "taskInfo");
        if (task == null || task.topActivity == null) {
            int targetId = XposedHelpers.getIntField(surface, "taskId");
            // Some stock swipe transitions supply only the wallpaper surface. The activity
            // manager has already resumed the destination by the time the visual fade starts.
            List<ActivityManager.RunningTaskInfo> front = context.getSystemService(ActivityManager.class).getRunningTasks(1);
            if (front.isEmpty() || (targetId >= 0 && front.get(0).taskId != targetId)) return false;
            task = front.get(0);
        }
        return isStart(context, task);
    }

    static boolean startIsTop(Context context) {
        List<ActivityManager.RunningTaskInfo> front = context.getSystemService(ActivityManager.class).getRunningTasks(1);
        return !front.isEmpty() && isStart(context, front.get(0));
    }

    private static boolean isStart(Context context, ActivityManager.RunningTaskInfo task) {
        boolean eligible = START.equals(task.topActivity)
                && XposedHelpers.getIntField(task, "displayId") == Display.DEFAULT_DISPLAY
                && XposedHelpers.getIntField(task, "userId") == (int) XposedHelpers.callMethod(context, "getUserId")
                && (int) XposedHelpers.callMethod(task, "getActivityType") == 2  // HOME
                && (int) XposedHelpers.callMethod(task, "getWindowingMode") == 1  // fullscreen
                && context.getSystemService(UserManager.class).isUserUnlocked()
                && !context.getSystemService(KeyguardManager.class).isDeviceSecure();
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Visual destination is WP Start: " + eligible);
        return eligible;
    }

    private static void shorten(ValueAnimator animator) {
        long delay = animator.getStartDelay();
        long duration = animator.getDuration();
        long shortened = Math.min(duration, 90L);
        if (delay == 0 && duration == shortened) return;
        // ColorOS reuses this animator for other destinations. Cancellation also dispatches onAnimationEnd.
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                animator.removeListener(this);
                if (animator.getStartDelay() == 0) animator.setStartDelay(delay);
                if (animator.getDuration() == shortened) animator.setDuration(duration);
            }
        });
        animator.setStartDelay(0);
        animator.setDuration(shortened);
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Start fade: " + delay + "+" + duration + " -> 0+" + shortened);
    }
}
