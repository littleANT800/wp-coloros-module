package rocks.gorjan.gokiwp.turnstile;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Picture;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Render the WP status row inside the app and keyguard headers on the tested SystemUI build. */
public final class WpStatusBar implements IXposedHookLoadPackage {
    static final String SYSTEM = "com.android.systemui";
    static final String HOME = "rocks.gorjan.gokiwp.zh";
    private WpNotifications notifications;
    private volatile String owner;
    private volatile Object state;
    private volatile WeakReference<StatusStrip> strip = new WeakReference<>(null);

    private boolean homeBarVisible = true;
    private int homeInk, homeWidth;
    private long homePaintTime;
    private float homeStart;
    private WeakReference<StatusStrip> lockStrip = new WeakReference<>(null);

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) throws Throwable {
        if (!SYSTEM.equals(p.packageName) || !SYSTEM.equals(p.processName)) return;
        ClassLoader loader = p.classLoader;
        Class<?> bar = loader.loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarView");
        Class<?> states = loader.loadClass("com.android.systemui.statusbar.StatusBarStateControllerImpl");
        Class<?> queue = loader.loadClass("com.android.systemui.statusbar.CommandQueue");
        Handler main = new Handler(Looper.getMainLooper());
        Method attributes = queue.getDeclaredMethod("onSystemBarAttributesChanged", int.class,
                int.class, Class.forName("[Lcom.android.internal.view.AppearanceRegion;", false, loader),
                boolean.class, int.class, int.class, String.class,
                Class.forName("[Lcom.android.internal.statusbar.LetterboxDetails;", false, loader));
        Method inflate = bar.getDeclaredMethod("onFinishInflate");
        XposedBridge.hookAllConstructors(states, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) { state = m.thisObject; }
        });
        XposedBridge.hookMethod(attributes, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) {
                if ((int) m.args[0] != Display.DEFAULT_DISPLAY) return;
                String pkg = (String) m.args[6];
                int requestedTypes = (int) m.args[5];
                main.post(() -> {
                    if (HOME.equals(pkg) && unlockedCollapsed())
                        homeBarVisible = (requestedTypes & WindowInsets.Type.statusBars()) != 0;
                    owner = pkg;
                    refreshStatusPolicy();
                });
            }
        });
        Class<?> header = loader.loadClass("com.android.systemui.statusbar.phone.KeyguardStatusBarView");
        XposedBridge.hookMethod(header.getDeclaredMethod("onFinishInflate"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) throws PackageManager.NameNotFoundException {
                ViewGroup root = (ViewGroup) m.thisObject;
                if (supported(root.getContext())) lockStrip = new WeakReference<>(attach(root, true));
            }
        });
        XposedBridge.hookMethod(inflate, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) throws PackageManager.NameNotFoundException {
                FrameLayout root = (FrameLayout) m.thisObject;
                Context c = root.getContext();
                if (!supported(c)) return;
                if (notifications == null) {
                    notifications = new WpNotifications(c.getApplicationContext(), WpStatusBar.this);
                    notifications.install(loader);
                    WakeToStart.install(loader);
                    new LockScreenReveal(c.getApplicationContext(), WpStatusBar.this).install(loader);
                }
                StatusStrip view = attach(root, false);
                if (view == null) return;
                strip = new WeakReference<>(view);
                refreshStatusPolicy();
                if (android.util.Log.isLoggable("WPStatusBar", android.util.Log.DEBUG))
                    android.util.Log.d("WPStatusBar", "Collapsed bar attached");
            }
        });
    }

    private static boolean supported(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(SYSTEM, 0).getLongVersionCode() == 179902L;
    }

    private StatusStrip attach(ViewGroup root, boolean lock) {
        View contents = root.findViewById(id(root.getContext(),
                lock ? "status_bar_content_container" : "status_bar_contents"));
        if (!(contents instanceof ViewGroup) || contents.getParent() != root) return null;
        StatusStrip view = new StatusStrip(root, (ViewGroup) contents, this, lock);
        if (!view.supported()) return null;
        int index = root.indexOfChild(contents);
        ViewGroup.LayoutParams lp = contents.getLayoutParams();
        root.removeViewAt(index);
        view.addView(contents, new FrameLayout.LayoutParams(-1, -1));
        root.addView(view, index, lp);
        return view;
    }

    Picture lockStatusFor(View root) {
        StatusStrip view = lockStrip.get();
        if (view == null || view.getRootView() != root.getRootView()) return null;
        return view.recordStatus();
    }

    void noteHomeLayout(int width, float start, int ink) {
        if (HOME.equals(owner)) {
            homeWidth = width;
            homeStart = start;
            homeInk = ink;
            homePaintTime = android.os.SystemClock.uptimeMillis();
        }
    }

    float lockStart(int width, float fallback) { return width == homeWidth ? homeStart : fallback; }
    boolean homeRowReady(long since) {
        StatusStrip view = strip.get();
        return homePaintTime >= since && HOME.equals(owner) && unlockedCollapsed()
                && view != null && view.fullyVisible();
    }

    boolean homeBarVisible() { return homeBarVisible; }
    int homeInk() { return homeInk; }

    private void refreshStatusPolicy() {
        StatusStrip view = strip.get();
        if (view != null) view.postInvalidateOnAnimation();
    }

    boolean showWpStrip() {
        return HOME.equals(owner) ? unlockedCollapsed() : inApp();
    }

    boolean unlockedCollapsed() {
        Object s = state;
        return s != null && XposedHelpers.getIntField(s, "mState") == 0 &&
                !XposedHelpers.getBooleanField(s, "mIsExpanded");
    }

    boolean inApp() {
        String pkg = owner;
        return pkg != null && !pkg.isEmpty() && !pkg.equals("android") &&
                !pkg.equals(SYSTEM) && !pkg.equals(HOME) && !pkg.equals("com.android.launcher") &&
                unlockedCollapsed();
    }

    static int id(Context c, String name) { return c.getResources().getIdentifier(name, "id", SYSTEM); }
}
