package rocks.gorjan.gokiwp.turnstile;

import android.app.ActivityManager.RunningTaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Rect;
import android.util.Log;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Selects the visual effect after ColorOS has already accepted a full-screen app launch. */
public final class AppOpenTransition implements IXposedHookLoadPackage {
    private static final String SYSTEM = "com.android.systemui";
    private static final String HOME = "rocks.gorjan.gokiwp.zh";
    private static final String MODULE = "rocks.gorjan.gokiwp.turnstile";
    private static final int OPEN = 1, TO_FRONT = 3, TO_BACK = 4;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam pkg) {
        if (!SYSTEM.equals(pkg.packageName) || !SYSTEM.equals(pkg.processName)) return;
        try {
            ClassLoader loader = pkg.classLoader;
            Class<?> handler = loader.loadClass("com.android.wm.shell.transition.DefaultTransitionHandler");
            Class<?> info = loader.loadClass("android.window.TransitionInfo");
            Class<?> change = loader.loadClass("android.window.TransitionInfo$Change");
            Method resolve = handler.getDeclaredMethod("loadAnimation", int.class, info, change,
                    int.class, boolean.class, boolean.class);
            Method springId = loader.loadClass("com.oplus.transition.SpringSlideAnimationController")
                    .getDeclaredMethod("getUseSpringSlideAnimResId", change);
            PageCorners.hookFrames(loader);
            Set<Object> pageChanges = Collections.synchronizedSet(
                    Collections.newSetFromMap(new WeakHashMap<>()));
            // ColorOS can replace the resolved animation later, while building its surface
            // animator. Keep the selected page effect on these two transition participants.
            XposedBridge.hookMethod(springId, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (pageChanges.contains(p.args[0])) p.setResult(-1);
                }
            });
            XposedBridge.hookMethod(resolve, new XC_MethodHook() {
                private Boolean supported;

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !(p.getResult() instanceof Animation)) return;
                    int type = (int) p.args[0];
                    if (type != OPEN && type != TO_FRONT) return;
                    Context host = (Context) XposedHelpers.getObjectField(p.thisObject, "mContext");
                    try {
                        if (supported == null) supported = host.getPackageManager()
                                .getPackageInfo(SYSTEM, 0).getLongVersionCode() == 179902L;
                        if (!supported) return;
                        String name = effectFor(p.args[1], p.args[2]);
                        if (name == null) return;
                        Rect bounds = (Rect) XposedHelpers.callMethod(p.args[2], "getEndAbsBounds");
                        if (bounds.isEmpty()) return;
                        Animation effect;
                        if ("wp_launcher_leave".equals(name)) {
                            Context launcher = host.createPackageContext(HOME, 0);
                            int id = launcher.getResources().getIdentifier(name, "anim", HOME);
                            if (id == 0) return;
                            effect = AnimationUtils.loadAnimation(launcher, id);
                        } else if ("wp_app_open".equals(name) && TilePageOpen.supported() &&
                                isStartTileLaunch(host, p.args[2])) {
                            effect = new TilePageOpen(bounds);
                            name = "wp_tile_app_open";
                        } else {
                            effect = new PageDepth("wp_app_open".equals(name), bounds);
                        }
                        effect.initialize(bounds.width(), bounds.height(), bounds.width(), bounds.height());
                        effect.scaleCurrentDuration(XposedHelpers.getFloatField(p.thisObject,
                                "mTransitionAnimationScaleSetting"));
                        pageChanges.add(p.args[2]);
                        p.setResult(effect);
                        if (Log.isLoggable("WPAppOpen", Log.DEBUG)) Log.d("WPAppOpen", name);
                    } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
                        // Home may have been upgraded between the transition and its first frame.
                    }
                }
            });
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            XposedBridge.log("WP app open: unavailable ColorOS renderer " + unavailable);
        }
    }

    private static boolean isStartTileLaunch(Context host, Object change) {
        RunningTaskInfo task = (RunningTaskInfo) XposedHelpers.callMethod(change, "getTaskInfo");
        if (task == null || task.topActivity == null) return false;
        try {
            android.os.Bundle reply = host.getContentResolver().call(
                    android.net.Uri.parse("content://" + HOME + ".lockpreview"),
                    "consumeTileLaunch", task.topActivity.getPackageName(), null);
            return reply != null && reply.getBoolean("tile");
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String effectFor(Object info, Object current) {
        if ((int) XposedHelpers.callMethod(info, "getFlags") != 0) return null;
        if ((int) XposedHelpers.callMethod(current, "getMode") == TO_BACK) {
            Object options = XposedHelpers.callMethod(current, "getAnimationOptions");
            if (options != null && MODULE.equals(XposedHelpers.callMethod(options, "getPackageName"))
                    && (int) XposedHelpers.callMethod(options, "getExitResId") == R.anim.wp_app_leave) {
                RunningTaskInfo task = (RunningTaskInfo) XposedHelpers.callMethod(current, "getTaskInfo");
                if (task != null && (int) XposedHelpers.callMethod(task, "getWindowingMode") == 1
                        && (int) XposedHelpers.callMethod(task, "getActivityType") == 1)
                    return "wp_app_leave";
            }
        }
        Object home = null, app = null;
        for (Object change : (List<?>) XposedHelpers.callMethod(info, "getChanges")) {
            RunningTaskInfo task = (RunningTaskInfo) XposedHelpers.callMethod(change, "getTaskInfo");
            if (task == null) continue;
            if ((int) XposedHelpers.callMethod(task, "getWindowingMode") != 1) return null;
            int mode = (int) XposedHelpers.callMethod(change, "getMode");
            ComponentName top = task.topActivity;
            if (top != null && HOME.equals(top.getPackageName()) && mode == TO_BACK && home == null) {
                home = change;
            } else if ((mode == OPEN || mode == TO_FRONT) && app == null && top != null
                    && !HOME.equals(top.getPackageName())
                    && (int) XposedHelpers.callMethod(task, "getActivityType") == 1) {
                app = change;
            } else return null;
        }
        if (home == null || app == null ||
                !XposedHelpers.callMethod(home, "getEndAbsBounds").equals(
                        XposedHelpers.callMethod(app, "getEndAbsBounds"))) return null;
        if (current == app) return "wp_app_open";
        return current == home ? "wp_launcher_leave" : null;
    }
}
