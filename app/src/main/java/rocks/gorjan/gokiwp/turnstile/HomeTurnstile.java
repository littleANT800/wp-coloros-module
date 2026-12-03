package rocks.gorjan.gokiwp.turnstile;

import android.animation.ValueAnimator;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Customizes the outgoing app's frame after the ColorOS gesture resolves to our Home. */
public final class HomeTurnstile implements IXposedHookLoadPackage {
    private static final String HOST = "com.android.launcher";
    private static final String HOME = "rocks.gorjan.gokiwp.zh";
    private static final long VERSION = 170030012L;
    private static final String CREATOR = "com.android.launcher3.anim.engine.creator." +
            "SwipeToHomeAnimCreator$Companion$buildSpringAnimation$";
    private volatile Page active;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam pkg) {
        if (!HOST.equals(pkg.packageName) || !HOST.equals(pkg.processName)) return;
        try {
            ClassLoader loader = pkg.classLoader;
            Class<?> updates = loader.loadClass(CREATOR + "6");
            Class<?> ends = loader.loadClass(CREATOR + "7");
            Class<?> fallback = loader.loadClass("com.android.quickstep.k2$a");
            Field factory = field(updates, "$homeAnimationFactory");
            Field endFactory = field(ends, "$homeAnimationFactory");
            Field owner = field(fallback, "w");
            Field context = field(loader.loadClass("com.android.quickstep.qa"), "c");
            Field state = field(updates, "$gestureState");
            Field intent = field(state.getType(), "a");
            Field flexible = field(updates, "$isFlexibleWindowScene");
            Field transform = field(updates, "$rectTransformHelper");
            Field bufferMatrix = field(transform.getType(), "d");
            Class<?> builder = loader.loadClass("xi.q$b");
            Method frame = updates.getDeclaredMethod("onUpdate", RectF.class, float.class,
                    float.class, float.class, float.class, float.class);
            Method setMatrix = builder.getDeclaredMethod("i", Matrix.class);
            Method setAlpha = builder.getDeclaredMethod("b", float.class);
            Method setCrop = builder.getDeclaredMethod("n", Rect.class);
            Method end = ends.getDeclaredMethod("onAnimationEnd", android.animation.Animator.class);

            XposedBridge.hookMethod(frame, new XC_MethodHook() {
                private final WeakHashMap<Object, Page> gestures = new WeakHashMap<>();

                @Override protected void beforeHookedMethod(MethodHookParam call) throws Exception {
                    Object renderer = call.thisObject;
                    Page page = gestures.get(renderer);
                    if (page == null) {
                        page = Page.SKIP;
                        Object animation = factory.get(renderer);
                        if (fallback.isInstance(animation) && !flexible.getBoolean(renderer)) {
                            Context host = (Context) context.get(owner.get(animation));
                            Intent home = (Intent) intent.get(state.get(renderer));
                            if (isSupportedHome(host, home)) {
                                Matrix matrix = (Matrix) bufferMatrix.get(transform.get(renderer));
                                page = new Page(animation, matrix);
                            }
                        }
                        gestures.put(renderer, page);
                    }
                    if (page != Page.SKIP) page.advance((float) call.args[1]);
                    active = page == Page.SKIP ? null : page;
                }
            });
            XposedBridge.hookMethod(setMatrix, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam call) {
                    Page page = active;
                    if (page != null && page.source == call.args[0] && page.fresh()) {
                        page.builder = call.thisObject;
                        call.args[0] = page.fold();
                    }
                }
            });
            XposedBridge.hookMethod(setAlpha, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam call) {
                    Page page = active;
                    if (page != null && page.builder == call.thisObject && page.fresh())
                        call.args[0] = page.opacity();
                }
            });
            XposedBridge.hookMethod(setCrop, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam call) {
                    Page page = active;
                    if (page == null || page.builder != call.thisObject || !page.fresh()) return;
                    Rect crop = (Rect) call.args[0];
                    if (crop == null || crop.isEmpty()) return;
                    if (page.initialCrop == null) page.initialCrop = new Rect(crop);
                    call.args[0] = page.initialCrop;
                }
            });
            XposedBridge.hookMethod(end, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam call) throws Exception {
                    Page page = active;
                    if (page != null && page.factory == endFactory.get(call.thisObject)) active = null;
                }
            });
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            XposedBridge.log("WP Turnstile: unsupported ColorOS animation callbacks: " + unsupported);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field result = type.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static boolean isSupportedHome(Context host, Intent intent)
            throws PackageManager.NameNotFoundException {
        if (!ValueAnimator.areAnimatorsEnabled() ||
                host.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT ||
                intent == null || !Intent.ACTION_MAIN.equals(intent.getAction()) ||
                !intent.hasCategory(Intent.CATEGORY_HOME)) return false;
        PackageManager pm = host.getPackageManager();
        ComponentName home = intent.getComponent();
        if (home == null) home = intent.resolveActivity(pm);
        return home != null && HOME.equals(home.getPackageName()) &&
                pm.getPackageInfo(HOST, 0).getLongVersionCode() == VERSION;
    }

    private static final class Page {
        static final Page SKIP = new Page(null, null);
        final Object factory;
        final Matrix source;
        final Matrix output = new Matrix();
        final float[] start = new float[9];
        final float[] values = new float[9];
        boolean captured;
        Object builder;
        Rect initialCrop;
        long lastUpdate;
        long firstUpdate = -1;
        float progress;

        Page(Object factory, Matrix source) {
            this.factory = factory;
            this.source = source;
        }

        void advance(float fraction) {
            lastUpdate = SystemClock.uptimeMillis();
            if (firstUpdate < 0) firstUpdate = lastUpdate;
            // The vendor spring nearly finishes while Quickstep still owns the display.
            // Keep the page readable through the handoff, following system animation speed.
            float duration = Math.max(1f, 540f * ValueAnimator.getDurationScale());
            float elapsed = (lastUpdate - firstUpdate) / duration;
            progress = Math.min(1f, Math.min(elapsed, Math.max(0f, fraction)));
        }

        boolean fresh() { return SystemClock.uptimeMillis() - lastUpdate < 120L; }

        Matrix fold() {
            if (!captured) {
                source.getValues(start);
                captured = true;
            }
            System.arraycopy(start, 0, values, 0, start.length);
            double angle = progress * Math.PI * 0.5;
            float width = Math.max(0.002f, (float) Math.cos(angle));
            float tilt = (float) Math.sin(angle) * width;
            values[Matrix.MSCALE_X] = start[Matrix.MSCALE_X] * width;
            values[Matrix.MSKEW_Y] = start[Matrix.MSKEW_Y] * width +
                    start[Matrix.MSCALE_Y] * 0.10f * tilt;
            output.setValues(values);
            return output;
        }

        float opacity() {
            return Math.min(1f, (1f - progress) / 0.20f);
        }
    }
}
