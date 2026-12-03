package rocks.gorjan.gokiwp.turnstile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Picture;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.DecelerateInterpolator;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Visuals only. The unmodified keyguard receives every event and decides whether to unlock. */
final class LockScreenReveal {
    private static final String TAG = "WPReveal";
    private static final Uri START = Uri.parse("content://" + WpStatusBar.HOME + ".lockpreview");
    private final Context context;
    private final WpStatusBar status;
    private Picture fixedStatus;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor loader = Executors.newSingleThreadExecutor(r -> new Thread(r, "WpLockPreview"));
    private final KeyguardManager keyguard;
    private final PowerManager power;
    private final int slop;
    private int generation;
    private boolean loading, watching, tracking, released, committed;
    private float downX, downY;
    private Bitmap tiles, wallpaper;
    private Sheet sheet;
    private ViewGroup window;
    private View presentation;
    private WindowManager presentationManager;
    private ValueAnimator settle;
    private long commitTime;
    private final Runnable returnToLock = () -> animate(false);

    LockScreenReveal(Context context, WpStatusBar status) {
        this.status = status;
        this.context = context;
        keyguard = context.getSystemService(KeyguardManager.class);
        power = context.getSystemService(PowerManager.class);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    void install(ClassLoader classes) {
        try {
            Class<?> view = classes.loadClass("com.android.systemui.shade.NotificationShadeWindowView");
            Class<?> mediator = classes.loadClass("com.android.systemui.keyguard.KeyguardViewMediator");
            Class<?> params = classes.loadClass(mediator.getName() + "$OplusStartKeyguardExitAnimParams");
            XposedBridge.hookMethod(view.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try { touch((ViewGroup) p.thisObject, (MotionEvent) p.args[0]); }
                    catch (RuntimeException | LinkageError e) { clearGesture(); debug("Gesture unavailable", e); }
                }
            });
            XposedBridge.hookMethod(mediator.getDeclaredMethod("handleStartKeyguardExitAnimation", params), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (Looper.myLooper() == Looper.getMainLooper()) commit(); else main.post(LockScreenReveal.this::commit);
                }
            });
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction("android.intent.action.USER_SWITCHED");
            filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                        clearAll();
                        main.postDelayed(LockScreenReveal.this::prepare, 65);
                    } else if (Intent.ACTION_USER_PRESENT.equals(i.getAction())) {
                        if (sheet != null) commit();
                        else clearAll();
                    } else clearAll();
                }
            }, filter, Context.RECEIVER_NOT_EXPORTED);
            main.post(this::prepare);
        } catch (ReflectiveOperationException | RuntimeException e) { XposedBridge.log(e); }
    }

    private boolean ordinaryLock() {
        return power.isInteractive() && keyguard.isKeyguardLocked() && !keyguard.isDeviceSecure()
                && ValueAnimator.areAnimatorsEnabled()
                && !context.getSystemService(AccessibilityManager.class).isTouchExplorationEnabled();
    }

    private void prepare() {
        if (loading || !ordinaryLock() || (tiles != null && wallpaper != null)) return;
        loading = true;
        int current = generation;
        loader.execute(() -> {
            Bitmap start = null, wall = null;
            try {
                if (WakeToStart.startIsTop(context)) {
                    Bundle reply = context.getContentResolver().call(START, "start", null, null);
                    start = reply == null ? null : reply.getParcelable("tiles", Bitmap.class);
                    if (start != null) {
                        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
                        Object wm = XposedHelpers.callStaticMethod(global, "getWindowManagerService");
                        wall = (Bitmap) XposedHelpers.callMethod(wm, "screenshotWallpaper");
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) { debug("Preview unavailable", e); }
            Bitmap desktop = start, lockWall = wall;
            main.post(() -> {
                if (current != generation) return;
                loading = false;
                if (!ordinaryLock()) return;
                tiles = desktop;
                wallpaper = lockWall;
                debug("Prepared tiles=" + (desktop != null) + " wallpaper=" + (lockWall != null), null);
            });
        });
    }

    private void touch(ViewGroup root, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                clearGesture();
                if (!ordinaryLock() || root.getDisplay() == null || root.getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY
                        || root.getHeight() <= root.getWidth() || !WakeToStart.startIsTop(context)) return;
                downX = e.getRawX(); downY = e.getRawY();
                // Leave shade pulls, the navigation area and the two lock-screen shortcuts alone.
                float edge = 72 * root.getResources().getDisplayMetrics().density;
                if (downY < edge || downY > root.getHeight() - slop * 3 ||
                        (downY > root.getHeight() - edge && (downX < edge || downX > root.getWidth() - edge))) return;
                prepare();
                fixedStatus = status.lockStatusFor(root);
                watching = true;
                window = root;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!watching || released || root != window) return;
                float delta = downY - e.getRawY();
                if (sheet == null) {
                    if (Math.abs(e.getRawX() - downX) > Math.max(slop, delta) || delta < -slop) {
                        clearGesture();
                        return;
                    }
                    if (delta < slop || tiles == null || wallpaper == null) return;
                    if (!ordinaryLock() || !WakeToStart.startIsTop(context)) { clearGesture(); return; }
                    int w = root.getWidth(), h = root.getHeight();
                    if (Math.abs((float)tiles.getWidth()/tiles.getHeight() - (float)w/h) > 0.08f) return;
                    // Record only the visible keyguard view, locally and for this gesture. The
                    // wallpaper is a separate system surface underneath that view.
                    Picture controls = new Picture();
                    Canvas c = controls.beginRecording(w, h);
                    try {
                        if (fixedStatus != null) c.clipOutRect(0, 0, w, fixedStatus.getHeight());
                        root.draw(c);
                    } finally { controls.endRecording(); }
                    sheet = new Sheet(tiles, wallpaper, controls, fixedStatus, status, w, h);
                    root.getOverlay().add(sheet);
                    attachPresentation(root);
                    tracking = true;
                    debug("Tracking", null);
                }
                moveSheet(sheet, delta);
                break;
            case MotionEvent.ACTION_UP:
                if (sheet != null && tracking) {
                    released = true;
                    // Usually the mediator commits on the next frame. If it doesn't, the
                    // original gesture was rejected and the lock sheet returns to rest.
                    if (sheet.offset < slop * 2) animate(false);
                    else main.postDelayed(returnToLock, 110);
                } else clearGesture();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                if (sheet != null && tracking) animate(false); else if (!released) clearGesture();
                break;
        }
    }

    private void commit() {
        if (sheet == null || committed) return;
        if (keyguard.isDeviceSecure()) { clearAll(); return; }
        committed = true;
        commitTime = SystemClock.uptimeMillis();
        animate(true);
    }

    private void animate(boolean leave) {
        main.removeCallbacks(returnToLock);
        if (sheet == null || (released && !tracking && settle == null)) return;
        if (settle != null) {
            settle.removeAllListeners();
            settle.cancel();
        }
        released = true;
        tracking = false;
        Sheet active = sheet;
        float target = leave ? active.getBounds().height() : 0;
        settle = ValueAnimator.ofFloat(active.offset, target);
        settle.setDuration(leave ? 82 : 145);
        settle.setInterpolator(new DecelerateInterpolator(1.2f));
        settle.addUpdateListener(a -> moveSheet(active, (float)a.getAnimatedValue()));
        settle.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                settle = null;
                if (sheet != active) return;
                if (leave) main.postDelayed(() -> finishReveal(active), 100);
                else clearGesture();
            }
        });
        debug(leave ? "Committed" : "Returning", null);
        settle.start();
    }

    private void finishReveal(Sheet active) {
        if (sheet != active) return;
        if (presentation == null || active.status == null || !active.homeBarVisible) { clearAll(); return; }
        // Stop covering the live tiles immediately. Only the header bridges SystemUI's
        // independent collapsed-bar fade, which can outlast the keyguard animation.
        active.headerOnly = true;
        if (window != null) window.getOverlay().remove(active);
        presentation.invalidate();
        waitForHomeRow(active);
    }

    private void waitForHomeRow(Sheet active) {
        if (sheet != active) return;
        if (status.inApp() || status.homeRowReady(commitTime) || SystemClock.uptimeMillis() - commitTime > 900) {
            presentation.postOnAnimation(() -> { if (sheet == active) clearAll(); });
            return;
        }
        presentation.postOnAnimation(() -> waitForHomeRow(active));
    }

    // The native shade surface itself fades during the last few frames. Present the same
    // composition in an input-transparent SystemUI window until the real Home is visible.
    private void attachPresentation(ViewGroup root) {
        int type = XposedHelpers.getStaticIntField(WindowManager.LayoutParams.class, "TYPE_STATUS_BAR_SUB_PANEL");
        Context wc = context.createWindowContext(root.getDisplay(), type, null);
        WindowManager wm = wc.getSystemService(WindowManager.class);
        View overlay = new View(wc) {
            @Override protected void onDraw(Canvas canvas) {
                if (sheet != null) sheet.draw(canvas);
            }
        };
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1, type,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        lp.setTitle("WP Start unlock");
        try {
            wm.addView(overlay, lp);
            presentationManager = wm;
            presentation = overlay;
        } catch (WindowManager.BadTokenException | SecurityException e) {
            debug("Using keyguard window", e);
        }
    }

    private void moveSheet(Sheet moving, float y) {
        moving.move(y);
        if (presentation != null) presentation.invalidate();
    }

    private void clearGesture() {
        main.removeCallbacks(returnToLock);
        if (settle != null) { settle.removeAllListeners(); settle.cancel(); settle = null; }
        if (presentation != null) {
            presentationManager.removeViewImmediate(presentation);
            presentation = null;
            presentationManager = null;
        }
        if (sheet != null && window != null) window.getOverlay().remove(sheet);
        fixedStatus = null; sheet = null; window = null; watching = false; tracking = false; released = false; committed = false;
    }

    private void clearAll() {
        generation++; loading = false; tiles = null; wallpaper = null;
        clearGesture();
    }

    private static void debug(String message, Throwable e) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message, e);
    }

    private static final class Sheet extends Drawable {
        private final Bitmap tiles, wallpaper;
        private final Picture controls, status;
        private final boolean homeBarVisible;
        private final Paint homeTint = new Paint();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect wallSource, full;
        private float offset;
        private boolean headerOnly;

        Sheet(Bitmap tiles, Bitmap wallpaper, Picture controls, Picture status, WpStatusBar bar, int w, int h) {
            this.tiles = tiles; this.wallpaper = wallpaper; this.controls = controls; this.status = status;
            homeBarVisible = bar.homeBarVisible();
            if (bar.homeInk() != 0) homeTint.setColorFilter(new PorterDuffColorFilter(bar.homeInk(), PorterDuff.Mode.SRC_IN));
            full = new Rect(0,0,w,h);
            setBounds(full);
            float scale = Math.max((float)w / wallpaper.getWidth(), (float)h / wallpaper.getHeight());
            int sw = Math.min(wallpaper.getWidth(), Math.round(w/scale));
            int sh = Math.min(wallpaper.getHeight(), Math.round(h/scale));
            int x = (wallpaper.getWidth()-sw)/2, y = (wallpaper.getHeight()-sh)/2;
            wallSource = new Rect(x, y, x+sw, y+sh);
        }
        void move(float dy) {
            offset = Math.max(0, Math.min(dy, full.height()));
            invalidateSelf();
        }
        @Override public void draw(Canvas c) {
            int body = c.save();
            if (headerOnly) c.clipRect(0, 0, full.width(), status.getHeight());
            c.drawBitmap(tiles, null, full, paint);
            c.restoreToCount(body);
            int save = c.save();
            c.translate(0,-offset);
            c.clipRect(full);
            c.drawBitmap(wallpaper,wallSource,full,paint);
            c.drawPicture(controls);
            c.restoreToCount(save);
            if (status == null) return;
            float edge = full.height() - offset;
            if (edge >= status.getHeight()) {
                c.drawPicture(status);
                return;
            }
            // The exposed part of the desktop uses its own foreground color and fullscreen preference.
            int lockPart = c.save();
            c.clipRect(0, 0, full.width(), edge);
            c.drawPicture(status);
            c.restoreToCount(lockPart);
            if (homeBarVisible) {
                int homePart = c.save();
                c.clipRect(0, edge, full.width(), status.getHeight());
                c.saveLayer(0, edge, full.width(), status.getHeight(), homeTint);
                c.drawPicture(status);
                c.restoreToCount(homePart);
            }
        }
        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
