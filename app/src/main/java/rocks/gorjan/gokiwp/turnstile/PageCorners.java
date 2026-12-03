package rocks.gorjan.gokiwp.turnstile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.view.SurfaceControl;
import android.view.animation.Transformation;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** The two black corners are children of the opening task and share its frame transaction. */
final class PageCorners extends AnimatorListenerAdapter {
    private static final float[] BLACK = {0, 0, 0};
    private final Rect frame;
    private final float[] values = new float[9];
    private SurfaceControl top, bottom;
    private boolean finished;

    PageCorners(Rect frame) { this.frame = frame; }

    static void hookFrames(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> adapter = loader.loadClass(
                "com.android.wm.shell.transition.DefaultSurfaceAnimator$DefaultAnimationAdapter");
        XposedBridge.hookMethod(adapter.getDeclaredMethod("applyTransformation", ValueAnimator.class,
                long.class), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable()) return;
                Object adapter = p.thisObject;
                Object anim = XposedHelpers.getObjectField(adapter, "mAnim");
                if (anim instanceof TilePageOpen) {
                    ((TilePageOpen) anim).draw((ValueAnimator) p.args[0],
                            (SurfaceControl) XposedHelpers.getObjectField(adapter, "mLeash"),
                            (SurfaceControl.Transaction) XposedHelpers.getObjectField(adapter, "mTransaction"));
                    return;
                }
                if (!(anim instanceof PageDepth) || !((PageDepth) anim).entering) return;
                PageCorners corners = ((PageDepth) anim).corners;
                if (corners.finished) return;
                corners.draw((ValueAnimator) p.args[0],
                        (SurfaceControl) XposedHelpers.getObjectField(adapter, "mLeash"),
                        (SurfaceControl.Transaction) XposedHelpers.getObjectField(adapter, "mTransaction"),
                        (Transformation) XposedHelpers.getObjectField(adapter, "mTransformation"));
            }
        });
    }

    private SurfaceControl makeCorner(SurfaceControl parent, String name, SurfaceControl.Transaction tx) {
        SurfaceControl.Builder builder = new SurfaceControl.Builder().setParent(parent).setName(name);
        XposedHelpers.callMethod(builder, "setColorLayer");
        SurfaceControl corner = builder.build();
        try {
            XposedHelpers.callMethod(tx, "setColor", corner, BLACK);
            tx.setLayer(corner, Integer.MAX_VALUE).setCrop(corner, frame).setVisibility(corner, true);
            return corner;
        } catch (RuntimeException | LinkageError | XposedHelpers.InvocationTargetError e) {
            tx.reparent(corner, null);
            corner.release();
            throw e;
        }
    }

    private void draw(ValueAnimator animator, SurfaceControl parent, SurfaceControl.Transaction tx,
                      Transformation transformation) {
        if (tx == null || parent == null || !parent.isValid()) return;
        transformation.getMatrix().getValues(values);
        float slope = -2 * values[Matrix.MSKEW_Y];
        if (slope <= 0.0001f && top == null) return;
        try {
            if (top == null) {
                animator.addListener(this);
                top = makeCorner(parent, "WP upper corner", tx);
                bottom = makeCorner(parent, "WP lower corner", tx);
            }
            // In task space the content already leans by -slope / 2. The two
            // resulting screen edges must meet the far edge at +inset and -inset.
            XposedHelpers.callMethod(tx, "setMatrix", top, 1f, 1.5f * slope, 0f, 1f);
            tx.setPosition(top, 0, -frame.height());
            XposedHelpers.callMethod(tx, "setMatrix", bottom, 1f, -0.5f * slope, 0f, 1f);
            tx.setPosition(bottom, 0, frame.height());
        } catch (RuntimeException | LinkageError | XposedHelpers.InvocationTargetError e) {
            finished = true;
            remove(tx);
            animator.removeListener(this);
            XposedBridge.log("WP page corners: " + e);
        }
    }

    private void remove(SurfaceControl.Transaction tx) {
        if (top != null) { tx.reparent(top, null); top.release(); top = null; }
        if (bottom != null) { tx.reparent(bottom, null); bottom.release(); bottom = null; }
    }

    @Override public void onAnimationEnd(Animator animator) {
        finished = true;
        animator.removeListener(this);
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            remove(tx);
            tx.apply();
        }
    }
}
