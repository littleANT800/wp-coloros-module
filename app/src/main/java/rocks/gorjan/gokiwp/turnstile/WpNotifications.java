package rocks.gorjan.gokiwp.turnstile;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.TextView;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Notification presentation for SystemUI 17.99.02. The native heads-up row owns all input. */
final class WpNotifications {
    private static final String HOME = WpStatusBar.HOME;
    private static final String BASE = "rocks.gorjan.gokixp.";
    static final ComponentName PANEL = new ComponentName(HOME, BASE + "wp81.GlobalActionCenterActivity");
    private static final ComponentName START = new ComponentName(HOME, BASE + "MainActivity");
    private static final ComponentName LISTENER = new ComponentName(HOME, BASE + "NotificationListenerService");
    private final Context context;
    private final WpStatusBar bar;
    private final TextPaint ink = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface titleFace = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Typeface bodyFace = Typeface.create("sans-serif", Typeface.NORMAL);
    private volatile int accent = 0xff0050a4;
    private long checked;
    private boolean enabled;
    private float downX, downY;
    private boolean tracking;
    private boolean supportsPull;
    private PanelPull pull;
    private VelocityTracker velocity;
    private int titleId, textId, messageId, conversationId, actionsId;
    WpNotifications(Context context, WpStatusBar bar) { this.context = context; this.bar = bar; }

    void install(ClassLoader loader) {
        try {
            Class<?> window = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowView");
            Method dispatch = window.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            XposedBridge.hookMethod(dispatch, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    touch(p, (View) p.thisObject, (MotionEvent) p.args[0], dispatch);
                }
            });
            // The scrollable tile wall receives pulls started below the system status row.
            // It asks whether the same global panel is available before opening it itself.
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    if (isOrderedBroadcast() && configured()) setResultCode(Activity.RESULT_OK);
                }
            }, new IntentFilter(HOME + ".QUERY_WP_ACTION_CENTER"), Context.RECEIVER_EXPORTED);
            Class<?> row = loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
            Class<?> host = loader.loadClass("com.oplus.systemui.notification.headsup.windowframe.HeadsUpLayout");
            titleId = androidId("title"); textId = androidId("text"); messageId = androidId("message_text");
            conversationId = androidId("conversation_text"); actionsId = androidId("actions_container");
            XposedBridge.hookMethod(row.getDeclaredMethod("dispatchDraw", Canvas.class), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ViewGroup v = (ViewGroup) p.thisObject;
                    if (host.isInstance(v.getParent()) && bar.unlockedCollapsed() && configured() &&
                            banner(v, (Canvas) p.args[0])) p.setResult(null);
                }
            });
            HandlerThread thread = new HandlerThread("WpNotificationTheme");
            thread.start();
            Handler reader = new Handler(thread.getLooper());
            Uri uri = Uri.parse("content://" + HOME + ".theme/theme");
            reader.post(() -> {
                try {
                    context.getContentResolver().registerContentObserver(uri, false, new ContentObserver(reader) {
                        @Override public void onChange(boolean self) { readAccent(uri); }
                    });
                } catch (RuntimeException ignored) { }
                readAccent(uri);
            });
        } catch (ReflectiveOperationException | RuntimeException e) { XposedBridge.log(e); }
    }

    private void readAccent(Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) accent = c.getInt(c.getColumnIndexOrThrow("accent"));
        } catch (RuntimeException ignored) { }
    }

    private int androidId(String name) { return context.getResources().getIdentifier(name, "id", "android"); }

    private boolean configured() {
        long now = SystemClock.uptimeMillis();
        if (now - checked < 1000) return enabled;
        checked = now;
        PackageManager pm = context.getPackageManager();
        ComponentName home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(pm);
        enabled = false;
        if (home != null && HOME.equals(home.getPackageName())) {
            try {
                android.os.Bundle meta = pm.getActivityInfo(PANEL, PackageManager.GET_META_DATA).metaData;
                supportsPull = meta != null && meta.getBoolean(PanelPull.EXTRA);
                enabled = true;
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return enabled;
    }

    private boolean canOpen() {
        if (!bar.showWpStrip() || !configured() || context.getSystemService(KeyguardManager.class).isKeyguardLocked()
                || context.getSystemService(AccessibilityManager.class).isTouchExplorationEnabled()) return false;
        // Start and the translucent panel share a package. Only Start is a new pull target.
        if (!bar.inApp() && !startIsForeground()) return false;
        String listeners = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        if (listeners != null) for (String item : listeners.split(":")) {
            if (LISTENER.equals(ComponentName.unflattenFromString(item))) return true;
        }
        return false;
    }

    private boolean startIsForeground() {
        java.util.List<ActivityManager.RunningTaskInfo> tasks =
                context.getSystemService(ActivityManager.class).getRunningTasks(1);
        return !tasks.isEmpty() && START.equals(tasks.get(0).topActivity);
    }

    private void touch(XC_MethodHook.MethodHookParam p, View view, MotionEvent e, Method dispatch) throws Throwable {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            finishTouch(MotionEvent.ACTION_CANCEL, e.getRawY());
            downX = e.getRawX(); downY = e.getRawY();
            tracking = e.getX() < view.getWidth() * .67f && canOpen();
            if (tracking) velocity = VelocityTracker.obtain();
        }
        if (!tracking) return;
        velocity.addMovement(e);
        float y = e.getRawY();
        float dy = y - downY;
        boolean downward = dy > ViewConfiguration.get(context).getScaledTouchSlop()
                && dy > Math.abs(e.getRawX() - downX);

        if (action == MotionEvent.ACTION_MOVE && pull == null && supportsPull && downward) {
            PanelPull next = new PanelPull();
            if (startPanel(next)) pull = next;
        }
        if (action == MotionEvent.ACTION_MOVE && pull != null) pull.move(y);

        if (action == MotionEvent.ACTION_UP) {
            boolean claimed = pull != null;
            finishTouch(action, y);
            if (!claimed && downward && canOpen()) claimed = startPanel(null);
            if (!claimed) {
                // Preserve a tap, including the original pointer source and coordinates.
                MotionEvent down = MotionEvent.obtain(e);
                down.setAction(MotionEvent.ACTION_DOWN);
                down.setLocation(e.getX() + downX - e.getRawX(), e.getY() + downY - y);
                try { XposedBridge.invokeOriginalMethod(dispatch, view, new Object[]{down}); }
                finally { down.recycle(); }
                return;
            }
        } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            finishTouch(MotionEvent.ACTION_CANCEL, y);
        }
        p.setResult(true);
    }

    private boolean startPanel(PanelPull gesture) {
        Intent open = new Intent().setComponent(PANEL).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (gesture != null) open.putExtra(PanelPull.EXTRA, gesture.source);
        try {
            context.startActivity(open);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void finishTouch(int action, float y) {
        if (pull != null) {
            velocity.computeCurrentVelocity(1000);
            pull.end(action, y, velocity.getYVelocity());
            pull = null;
        }
        if (velocity != null) velocity.recycle();
        velocity = null;
        tracking = false;
    }

    private boolean banner(ViewGroup row, Canvas canvas) {
        // Only paint an ordinary, already visible system template. Calls, reply buttons,
        // custom layouts and redacted notifications retain their native presentation.
        if (visible(row, actionsId) != null || context.getSystemService(KeyguardManager.class).isKeyguardLocked()) return false;
        TextView title = label(row, titleId);
        if (title == null) title = label(row, conversationId);
        TextView body = label(row, textId);
        if (body == null) body = label(row, messageId);
        if (title == null || body == null || title.getLayout() == null || body.getLayout() == null) return false;
        float density = row.getResources().getDisplayMetrics().density;
        float scaled = row.getResources().getDisplayMetrics().scaledDensity;
        float height = Math.min(row.getHeight(), 72 * density);
        float left = 15 * density, width = row.getWidth() - 2 * left;
        if (width <= 0 || height < 40 * density) return false;
        canvas.drawColor(accent);
        float line = Math.min(19 * scaled, height * .31f);
        drawLine(canvas, title.getLayout().getText(), left, height * .5f - line * .53f, width, line, titleFace);
        drawLine(canvas, body.getLayout().getText(), left, height * .5f + line * .66f, width, line * .88f, bodyFace);
        return true;
    }

    private void drawLine(Canvas c, CharSequence text, float x, float center, float width, float size, Typeface face) {
        ink.setColor(Color.WHITE); ink.setTypeface(face); ink.setTextSize(size);
        String line = TextUtils.ellipsize(text.toString().replace('\n',' '), ink, width, TextUtils.TruncateAt.END).toString();
        c.drawText(line, x, center - (ink.ascent() + ink.descent()) / 2f, ink);
    }

    private TextView label(View v, int id) {
        View child = visible(v, id);
        return child instanceof TextView && ((TextView) child).length() > 0 ? (TextView) child : null;
    }

    private View visible(View v, int id) {
        if (id == 0 || v.getVisibility() != View.VISIBLE || v.getAlpha() <= .02f ||
                v.getWidth() == 0 || v.getHeight() == 0) return null;
        if (v.getId() == id) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = visible(group.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }
}
