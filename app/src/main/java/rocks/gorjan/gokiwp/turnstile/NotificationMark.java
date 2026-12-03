package rocks.gorjan.gokiwp.turnstile;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

/** Cache the alpha silhouette once, so the same glyph can follow both system bar tints. */
final class NotificationMark {
    private static final int SIZE = 64;
    private NotificationMark() {}

    static Bitmap from(Drawable source, Resources res) {
        if (source == null) return null;
        if (source instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) source;
            Drawable mono = adaptive.getMonochrome();
            if (mono != null) source = mono;
        }
        Drawable.ConstantState state = source.getConstantState();
        if (state == null) return null;
        Drawable icon = state.newDrawable(res).mutate();
        icon.setTintList(null);
        icon.clearColorFilter();
        Bitmap pixels = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(pixels);
        int w = Math.max(1, icon.getIntrinsicWidth()), h = Math.max(1, icon.getIntrinsicHeight());
        float scale = (float) SIZE / Math.max(w,h);
        int dx = (SIZE-Math.round(w*scale))/2, dy = (SIZE-Math.round(h*scale))/2;
        icon.setBounds(dx,dy,SIZE-dx,SIZE-dy);
        icon.draw(c);
        int[] rgb = new int[SIZE*SIZE];
        pixels.getPixels(rgb,0,SIZE,0,0,SIZE,SIZE);
        Rect bounds = new Rect(SIZE,SIZE,0,0);
        int count = 0;
        for (int y=0; y<SIZE; y++) for (int x=0; x<SIZE; x++) {
            if (Color.alpha(rgb[y*SIZE+x]) <= 96) continue;
            bounds.left = Math.min(bounds.left,x); bounds.right = Math.max(bounds.right,x+1);
            bounds.top = Math.min(bounds.top,y); bounds.bottom = Math.max(bounds.bottom,y+1);
            count++;
        }
        if (bounds.isEmpty()) return null;
        // Some notifications supply an opaque launcher badge as a small icon. Tinting
        // its alpha alone loses the entire logo. Remove each row's background instead.
        if (count > .82f*bounds.width()*bounds.height()) {
            int[] fg = new int[rgb.length];
            int ink = 0;
            for (int y=bounds.top; y<bounds.bottom; y++) {
                int start = bounds.left, end = bounds.right-1;
                while (start<end && Color.alpha(rgb[y*SIZE+start])<200) start++;
                while (end>start && Color.alpha(rgb[y*SIZE+end])<200) end--;
                int inset = Math.min(2,(end-start)/4);
                int a = rgb[y*SIZE+start+inset], b = rgb[y*SIZE+end-inset];
                for (int x=start; x<=end; x++) {
                    float t = (float)(x-start)/Math.max(1,end-start);
                    int color = rgb[y*SIZE+x];
                    float diff = Math.max(distance(Color.red(color),Color.red(a),Color.red(b),t),
                            Math.max(distance(Color.green(color),Color.green(a),Color.green(b),t),
                                    distance(Color.blue(color),Color.blue(a),Color.blue(b),t)));
                    int alpha = Math.round(Math.min(1,Math.max(0,(diff-18)/76))*Color.alpha(color));
                    fg[y*SIZE+x] = (alpha<<24) | 0xffffff;
                    if (alpha>80) ink++;
                }
            }
            // A solid dot or a stripe has no recognisable mark. Try the stock app icon.
            if (ink < .025f*count || ink > .68f*count) return null;
            pixels.setPixels(fg,0,SIZE,0,0,SIZE,SIZE);
        }
        return pixels.extractAlpha();
    }

    private static float distance(int value, int left, int right, float fraction) {
        return Math.abs(value-(left+(right-left)*fraction));
    }
}
