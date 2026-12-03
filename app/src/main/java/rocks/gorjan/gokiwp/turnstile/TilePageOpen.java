package rocks.gorjan.gokiwp.turnstile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.animation.Animation;
import android.view.animation.LinearInterpolator;
import android.view.animation.Transformation;

import java.lang.reflect.Method;

/** ColorOS task containers accept the full perspective projection of a Metro page. */
final class TilePageOpen extends Animation {
    private static final Method SET_PROJECTION = projectionMethod();
    private static final float[] IDENTITY = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};

    private final RenderNode page = new RenderNode("WP Start tile opening");
    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final float[] projection = IDENTITY.clone();
    private final float[] right = new float[2];
    private final int width;
    private boolean active;
    private boolean failed;

    TilePageOpen(Rect bounds) {
        width = bounds.width();
        page.setPosition(0, 0, width, bounds.height());
        page.setPivotX(0f);
        page.setPivotY(bounds.height() / 2f);
        page.setCameraDistance(8000f / 160f);
        setDuration(260);
        setInterpolator(new LinearInterpolator());
    }

    private static Method projectionMethod() {
        try {
            return SurfaceControl.Transaction.class.getMethod(
                    "setTransformationMatrix4x4", SurfaceControl.class, float[].class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    static boolean supported() { return SET_PROJECTION != null; }

    @Override protected void applyTransformation(float t, Transformation out) {
        float remaining = (1f - t) * (1f - t);
        page.setRotationY(70f * remaining);
        page.getMatrix(matrix);
        matrix.getValues(values);
        // Row-major homography on the z=0 plane. Both edges and every line of text
        // receive the same perspective division as View.rotationY in Music.
        projection[0] = values[0];
        projection[1] = values[1];
        projection[3] = values[2];
        projection[4] = values[3];
        projection[5] = values[4];
        projection[7] = values[5];
        projection[12] = values[6];
        projection[13] = values[7];
        projection[15] = values[8];
        out.setAlpha(1f - remaining);
        if (failed) {
            right[0] = width;
            right[1] = 0;
            matrix.mapPoints(right);
            out.getMatrix().setScale(right[0] / width, 1f);
        }
    }

    void draw(ValueAnimator animator, SurfaceControl leash, SurfaceControl.Transaction tx) {
        if (failed || tx == null || leash == null || !leash.isValid()) return;
        if (!active) {
            active = true;
            animator.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator ending) {
                    ending.removeListener(this);
                    if (!leash.isValid()) return;
                    try (SurfaceControl.Transaction cleanup = new SurfaceControl.Transaction()) {
                        if (write(cleanup, leash, IDENTITY)) cleanup.apply();
                    }
                }
            });
        }
        if (!write(tx, leash, projection)) failed = true;
    }

    private static boolean write(SurfaceControl.Transaction tx, SurfaceControl leash, float[] value) {
        try {
            SET_PROJECTION.invoke(tx, leash, value);
            return true;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w("WPAppOpen", "Task projection unavailable", unavailable);
            return false;
        }
    }
}
