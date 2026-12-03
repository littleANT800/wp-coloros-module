package rocks.gorjan.gokiwp.turnstile;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class WpNavigation implements IXposedHookLoadPackage {
    private static final String SYSTEM = "com.android.systemui";
    private static final String HOME = "rocks.gorjan.gokiwp.zh";
    private static final String MODULE = "rocks.gorjan.gokiwp.turnstile";
    private static final String QUERY = HOME + ".QUERY_WP_KEYS";
    private static final String KEY = HOME + ".WP_KEY";
    private enum Slot { BACK, START, SEARCH }
    private static final class Button {
        final Slot slot;
        final Drawable icon;
        final CharSequence originalDescription;
        boolean tracking;
        boolean held;
        float downX, downY;
        Runnable hold;
        Button(Slot slot, Drawable icon, CharSequence description) {
            this.slot = slot;
            this.icon = icon;
            this.originalDescription = description;
        }
    }

    private final WeakHashMap<View, Button> buttons = new WeakHashMap<>();
    private Context resources;
    private boolean active;
    private View recent;
    private Method overrideTask;
    private long lastCheck;
    private boolean supportedHome;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam pkg) {
        if (!SYSTEM.equals(pkg.packageName) || !SYSTEM.equals(pkg.processName)) return;
        try {
            ClassLoader loader = pkg.classLoader;
            Class<?> bar = loader.loadClass("com.oplusos.systemui.navigationbar.OplusNavigationBarView");
            Class<?> base = bar.getSuperclass();
            Class<?> button = loader.loadClass("com.android.systemui.navigationbar.views.buttons.KeyButtonView");
            Class<?> icon = loader.loadClass("com.android.systemui.navigationbar.views.buttons.KeyButtonDrawable");
            Method touch = button.getDeclaredMethod("onTouchEvent", MotionEvent.class);
            Method access = button.getDeclaredMethod("performAccessibilityActionInternal", int.class, Bundle.class);
            Method draw = icon.getDeclaredMethod("draw", Canvas.class);
            Method layout = base.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class);
            overrideTask = ActivityOptions.class.getMethod("setOverrideTaskTransition", boolean.class);

            XposedBridge.hookMethod(layout, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) throws Exception {
                    if (bar.isInstance(p.thisObject)) bind((View) p.thisObject);
                }
            });
            XposedBridge.hookMethod(draw, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active) return;
                    Drawable stock = (Drawable) p.thisObject;
                    if (!(stock.getCallback() instanceof ImageView)) return;
                    Button b = buttons.get(stock.getCallback());
                    if (b == null) return;
                    float dark = (float) XposedHelpers.callMethod(stock, "getDarkIntensity");
                    int grey = Math.round(255 * (1f - dark));
                    b.icon.setTint(Color.rgb(grey, grey, grey));
                    b.icon.setAlpha(stock.getAlpha());
                    Rect bounds = stock.getBounds();
                    // Launcher vectors include their own optical padding.
                    int size = Math.round(1.46f * Math.min(bounds.width(), bounds.height()));
                    int left = bounds.centerX() - size / 2;
                    int top = bounds.centerY() - size / 2;
                    b.icon.setBounds(left, top, left + size, top + size);
                    b.icon.draw((Canvas) p.args[0]);
                    p.setResult(null);
                }
            });
            XposedBridge.hookMethod(touch, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View v = (View) p.thisObject;
                    Button b = buttons.get(v);
                    MotionEvent event = (MotionEvent) p.args[0];
                    if (b != null && ((event.getActionMasked() == MotionEvent.ACTION_DOWN && available(v))
                            || b.tracking)) {
                        handleTouch(v, b, event);
                        p.setResult(true);
                    }
                }
            });
            XposedBridge.hookMethod(access, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    View v = (View) p.thisObject;
                    Button b = buttons.get(v);
                    if (b == null || !available(v)) return;
                    int action = (int) p.args[0];
                    if (action == AccessibilityNodeInfo.ACTION_CLICK && b.slot != Slot.BACK) {
                        launch(v, b.slot);
                        p.setResult(true);
                    } else if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK && b.slot == Slot.BACK) {
                        if (overview()) p.setResult(true);
                    }
                }
            });
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            XposedBridge.log("WP navigation: unavailable SystemUI interface " + unavailable);
        }
    }

    private void bind(View bar) throws Exception {
        Context host = bar.getContext();
        if (resources == null) {
            if (host.getPackageManager().getPackageInfo(SYSTEM, 0).getLongVersionCode() != 179902L) return;
            resources = host.createPackageContext(MODULE, 0);
            host.getApplicationContext().registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (isOrderedBroadcast() && active) setResultCode(Activity.RESULT_OK);
                }
            }, new IntentFilter(QUERY), Context.RECEIVER_EXPORTED);
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastCheck > 500) {
            lastCheck = now;
            ComponentName home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .resolveActivity(host.getPackageManager());
            supportedHome = home != null && HOME.equals(home.getPackageName());
        }
        active = supportedHome && Settings.Secure.getInt(host.getContentResolver(), "navigation_mode", -1) == 0;
        bindSlot(bar, "getBackButton", Slot.BACK, R.drawable.wp81_nav_back, "返回");
        bindSlot(bar, "getHomeButton", Slot.START, R.drawable.wp81_nav_windows, "Windows 开始");
        recent = bindSlot(bar, "getRecentsButton", Slot.SEARCH, R.drawable.wp81_nav_search, "搜索应用");
    }

    private View bindSlot(View bar, String dispatcher, Slot slot, int drawable, String label) {
        Object d = XposedHelpers.callMethod(bar, dispatcher);
        View v = (View) XposedHelpers.callMethod(d, "getCurrentView");
        if (!(v instanceof ImageView)) return null;
        Button b = buttons.get(v);
        if (!active) {
            if (b != null) {
                v.setContentDescription(b.originalDescription);
                buttons.remove(v);
                v.invalidate();
            }
            return null;
        }
        if (b == null) {
            buttons.put(v, new Button(slot, resources.getDrawable(drawable).mutate(), v.getContentDescription()));
            v.invalidate();
        }
        if (!label.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription()))
            v.setContentDescription(label);
        return v;
    }

    private boolean available(View v) {
        Context c = v.getContext();
        return active && v.isEnabled() && v.isShown() &&
                !c.getSystemService(KeyguardManager.class).isKeyguardLocked() &&
                c.getSystemService(ActivityManager.class).getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE;
    }

    private void handleTouch(View v, Button b, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                b.tracking = true;
                b.held = false;
                b.downX = e.getX();
                b.downY = e.getY();
                v.setPressed(true);
                if (b.slot == Slot.BACK) {
                    b.hold = () -> {
                        if (v.isPressed() && available(v) && overview()) {
                            b.held = true;
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        }
                    };
                    v.postDelayed(b.hold, ViewConfiguration.getLongPressTimeout());
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(e.getX() - b.downX, e.getY() - b.downY) >
                        ViewConfiguration.get(v.getContext()).getScaledTouchSlop() * 2)
                    v.setPressed(false);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (b.hold != null) v.removeCallbacks(b.hold);
                b.hold = null;
                boolean tap = e.getActionMasked() == MotionEvent.ACTION_UP && v.isPressed() && !b.held;
                b.tracking = false;
                v.setPressed(false);
                if (tap && available(v)) {
                    if (b.slot == Slot.BACK) {
                        // Retain Android's native Back dispatch, including IME dismissal.
                        v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
                    } else {
                        launch(v, b.slot);
                    }
                }
                break;
        }
    }

    private boolean overview() {
        return recent != null && recent.isShown() && recent.performClick();
    }

    private void launch(View v, Slot slot) {
        Context host = v.getContext();
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        ComponentName target = home.resolveActivity(host.getPackageManager());
        if (target == null || !HOME.equals(target.getPackageName())) return;
        home.setComponent(target).putExtra(KEY, slot == Slot.SEARCH ? "search" : "start");
        try {
            ActivityOptions opts = ActivityOptions.makeCustomAnimation(resources,
                    R.anim.wp_home_arrive, R.anim.wp_app_leave);
            overrideTask.invoke(opts, true);
            opts.setLaunchDisplayId(v.getDisplay().getDisplayId());
            host.startActivity(home, opts.toBundle());
        } catch (ReflectiveOperationException | RuntimeException failure) {
            XposedBridge.log("WP navigation: default Home transition " + failure);
            host.startActivity(home);
        }
    }
}
