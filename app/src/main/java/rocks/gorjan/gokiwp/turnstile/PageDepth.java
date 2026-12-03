package rocks.gorjan.gokiwp.turnstile;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.view.animation.Animation;
import android.view.animation.LinearInterpolator;
import android.view.animation.Transformation;

/** Project the left hinge with the same Android camera used by MetroPageTransition. */
final class PageDepth extends Animation {
    final boolean entering;
    final Rect frame;
    final PageCorners corners;
    private final RenderNode page = new RenderNode("WP page geometry");
    private final Matrix projection = new Matrix();
    private final float[] edge = new float[2];
    private final float[] affine = {1, 0, 0, 0, 1, 0, 0, 0, 1};

    PageDepth(boolean entering, Rect bounds) {
        this.entering = entering;
        frame = new Rect(0, 0, bounds.width(), bounds.height());
        corners = entering ? new PageCorners(frame) : null;
        page.setPosition(0, 0, frame.width(), frame.height());
        page.setPivotX(0);
        page.setPivotY(frame.height() / 2f);
        // View.setCameraDistance(8000 * density) converts to RenderNode units using densityDpi.
        page.setCameraDistance(8000f / 160f);
        setDuration(260);
        setInterpolator(new LinearInterpolator());
    }

    @Override protected synchronized void applyTransformation(float t, Transformation out) {
        float remaining = (1f - t) * (1f - t);
        // Enter from behind the glass. On exit the far edge comes towards the viewer.
        // Keep the late fade and narrow final silhouette of the Windows-key transition.
        page.setRotationY(entering ? 70f * remaining : -85f * (1f - remaining));
        page.getMatrix(projection);
        edge[0] = frame.width();
        edge[1] = 0;
        projection.mapPoints(edge);
        float inset = edge[1];
        float pad = entering ? 0 : Math.max(0, -inset / 2);
        affine[Matrix.MSCALE_X] = edge[0] / frame.width();
        // A task layer accepts an affine matrix. Match the tilt of lines in the
        // lower half, including the app bar, and clip the two outer edges separately.
        affine[Matrix.MSKEW_Y] = -0.5f * inset / frame.width();
        affine[Matrix.MSCALE_Y] = 1f + 2 * pad / frame.height();
        affine[Matrix.MTRANS_Y] = -pad;
        out.getMatrix().setValues(affine);
        float fade = Math.max(0, (260 * t - 145) / 115);
        out.setAlpha(entering ? 1f - remaining : 1f - fade * fade);
    }
}
