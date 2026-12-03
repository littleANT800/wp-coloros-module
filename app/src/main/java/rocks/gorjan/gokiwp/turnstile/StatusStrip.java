package rocks.gorjan.gokiwp.turnstile;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Picture;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.BatteryManager;
import android.service.notification.StatusBarNotification;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.WeakHashMap;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** The stock subtree stays attached, measured and responsible for all input and system state. */
final class StatusStrip extends FrameLayout {
    private final WpStatusBar policy;
    private final ViewGroup stock, indicators;
    private ViewGroup notifications;
    private final int notificationId;
    private final TextView clock;
    private final View leftSide, rightSide, battery;
    private final ViewGroup bar;
    private final boolean lock;
    private final TextView carrier;
    private long clockMinute = -1;
    private String lockTime;
    private final int mobileId, typeId, typeImageId, roamingId, capsuleId;
    private final View[] exceptions;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path bolt = new Path();
    private final RectF markBounds = new RectF();
    private final int[] origin = new int[2], pos = new int[2];
    private final AccessibilityManager accessibility;
    private final HashMap<Integer, Radio> radios = new HashMap<>();
    private final WeakHashMap<ImageView, Mark> marks = new WeakHashMap<>();
    private boolean eligible, styled, broken, wasOrdinary;
    private final ViewTreeObserver.OnPreDrawListener appBarChanged = () -> {
        boolean current = ordinary();
        if (wasOrdinary != current) {
            wasOrdinary = current;
            invalidate();
        }
        return true;
    };
    private int percentage = -1, ink;
    private boolean charging;
    private float cy, density;

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
                percentage = level >= 0 && scale > 0 ? Math.min(100, Math.round(100f*level/scale)) : -1;
                charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            } else if ("android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED".equals(intent.getAction())) {
                checkHome();
            } else {
                clockMinute = -1;
            }
            invalidate();
        }
    };

    StatusStrip(ViewGroup bar, ViewGroup stock, WpStatusBar policy, boolean lock) {
        super(bar.getContext());
        this.policy = policy;
        this.bar = bar;
        this.stock = stock;
        this.lock = lock;
        clock = bar.findViewById(id(lock ? "keyguard_status_bar_clock" : "clock"));
        carrier = lock ? bar.findViewById(id("keyguard_carrier_text")) : null;
        indicators = bar.findViewById(id("statusIcons"));
        notificationId = id("notificationIcons");
        leftSide = bar.findViewById(id(lock ? "keyguard_status_bar_contents" : "status_bar_start_side_container"));
        rightSide = bar.findViewById(id(lock ? "status_icon_area" : "status_bar_end_side_container"));
        battery = bar.findViewById(id("battery"));
        mobileId = id("mobile_combo");
        typeId = id("mobile_type_text");
        typeImageId = id("mobile_type_image");
        roamingId = id("mobile_roaming_text");
        capsuleId = id("seeding_capsule_container");
        exceptions = new View[] { bar.findViewById(id("ongoing_activity_chip_primary")),
                bar.findViewById(id("ongoing_activity_chip_secondary")), bar.findViewById(id("prompt_view_group")),
                bar.findViewById(id("dynamic_icon_content")), bar.findViewById(id("privacy_chip_window")),
                bar.findViewById(id("operator_name")),
                bar.findViewById(id("notification_lights_out")), bar.findViewById(id("user_switcher_container")),
                bar.findViewById(id("multi_user_avatar")) };
        accessibility = getContext().getSystemService(AccessibilityManager.class);
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private int id(String name) { return WpStatusBar.id(getContext(), name); }

    boolean supported() {
        // Some children of the notification area are added by its controller after inflation.
        return (lock ? carrier != null : clock != null) && indicators != null && battery != null && leftSide != null && rightSide != null;
    }

    private void checkHome() {
        ComponentName home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .resolveActivity(getContext().getPackageManager());
        eligible = home != null && WpStatusBar.HOME.equals(home.getPackageName());
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(appBarChanged);
        checkHome();
        IntentFilter f = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        f.addAction("android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED");
        if (lock) {
            f.addAction(Intent.ACTION_TIME_TICK);
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(Intent.ACTION_LOCALE_CHANGED);
        }
        getContext().registerReceiver(changes, f, Context.RECEIVER_NOT_EXPORTED);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(appBarChanged);
        getContext().unregisterReceiver(changes);
        for (Radio r : radios.values()) r.stop();
        radios.clear();
        marks.clear();
        super.onDetachedFromWindow();
    }

    @Override public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        // A child can update its RenderNode without redrawing this parent. The WP
        // rendering also consumes its text, drawable, visibility and current tint.
        if (!broken) invalidate();
    }

    private static boolean visible(View v) {
        return v != null && v.isShown() && v.getAlpha() > .01f && v.getWidth() > 0 && v.getHeight() > 0;
    }

    private boolean solid(View v) {
        while (v != this) {
            if (!visible(v) || v.getAlpha() < .99f || !(v.getParent() instanceof View)) return false;
            v = (View) v.getParent();
        }
        return true;
    }

    private boolean ordinary() {
        if (!eligible || broken || getDisplay() == null || getDisplay().getDisplayId() != 0 || (!lock && !policy.showWpStrip()) || accessibility.isTouchExplorationEnabled() ||
                getLayoutDirection() != LAYOUT_DIRECTION_LTR || !solid(lock ? leftSide : clock) || !solid(battery)) return false;
        for (View v : exceptions) if (visible(v)) return false;
        // The capsule plug-in inflates its children after the initial layout.
        return !visible(bar.findViewById(capsuleId));
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if (child == stock && !broken) {
            int save = canvas.save();
            try {
                boolean previous = styled;
                styled = ordinary() && drawStrip(canvas);
                if (previous != styled && android.util.Log.isLoggable("WPStatusBar", android.util.Log.DEBUG))
                    android.util.Log.d("WPStatusBar", styled ? "WP app bar" : "System bar");
            } catch (RuntimeException | LinkageError | XposedHelpers.InvocationTargetError ex) {
                broken = true;
                styled = false;
                XposedBridge.log("WP status bar: native rendering restored: " + ex);
            } finally {
                canvas.restoreToCount(save);
            }
            if (styled) return false;
        }
        return super.drawChild(canvas, child, drawingTime);
    }

    private float dp(float value) { return value * density; }

    private float text(Canvas canvas, String value, float x, float size) {
        paint.setColor(ink);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(size));
        canvas.drawText(value, x, cy - (paint.ascent()+paint.descent())/2f, paint);
        return paint.measureText(value);
    }

    private boolean drawStrip(Canvas canvas) {
        density = getResources().getDisplayMetrics().density;
        getLocationInWindow(origin);
        leftSide.getLocationInWindow(pos);
        float x = pos[0] - origin[0] + leftSide.getPaddingLeft();
        if (lock) x = policy.lockStart(getWidth(), x);
        float leftEnd = pos[0] - origin[0] + leftSide.getWidth() - leftSide.getPaddingRight();
        cy = pos[1] - origin[1] + leftSide.getHeight()/2f;
        rightSide.getLocationInWindow(pos);
        float rightStart = pos[0] - origin[0] + rightSide.getPaddingLeft();
        float end = pos[0] - origin[0] + rightSide.getWidth() - rightSide.getPaddingRight();
        ink = lock ? carrier.getCurrentTextColor() : clock.getCurrentTextColor();
        String time = lock ? currentLockTime() : clock.getText().toString().trim();
        if (time.isEmpty() || percentage < 0 || leftEnd <= x || end <= rightStart) return false;

        paint.setTextSize(dp(14));
        float clockX = end - paint.measureText(time);
        float batteryX = clockX - dp(27);
        float otherX = batteryX - dp(3);
        float reserve = 0;
        boolean activeSim = false;
        for (int i=0; i<indicators.getChildCount(); i++) {
            View v = indicators.getChildAt(i);
            if (!renderedIndicator(v)) continue;
            if (v.getId() == mobileId) {
                reserve += mobileWidth(v);
                if (lock && mobileLevel(v) >= 0) activeSim = true;
            } else otherX -= stockWidth(v);
        }
        // Retain the carrier's emergency/no-service message if no SIM has service.
        if ((lock && !activeSim) || otherX < rightStart || x + reserve > leftEnd) return false;
        if (!lock) policy.noteHomeLayout(getWidth(), x, ink);

        for (int i=0; i<indicators.getChildCount(); i++) {
            View v = indicators.getChildAt(i);
            if (!renderedIndicator(v)) continue;
            if (v.getId() == mobileId) x += mobile(canvas, v, x);
            else { drawNative(canvas, v, otherX); otherX += stockWidth(v); }
        }
        if (!lock && (notifications == null || !notifications.isAttachedToWindow()))
            notifications = stock.findViewById(notificationId);
        if (visible(notifications)) drawNotifications(canvas, notifications, x, leftEnd);
        drawBattery(canvas, batteryX);
        text(canvas, time, clockX, 14);
        return true;
    }

    private String currentLockTime() {
        long now = System.currentTimeMillis();
        if (now / 60000 != clockMinute) {
            lockTime = android.text.format.DateFormat.getTimeFormat(getContext()).format(new java.util.Date(now));
            clockMinute = now / 60000;
        }
        return lockTime;
    }

    boolean fullyVisible() {
        if (!isShown() || getWindowVisibility() != VISIBLE) return false;
        for (View v = this; v != null; v = v.getParent() instanceof View ? (View)v.getParent() : null)
            if (v.getAlpha() < .99f || v.getTranslationY() < -1) return false;
        return styled;
    }

    Picture recordStatus() {
        if (!ordinary() || getWidth() <= 0 || getHeight() <= 0) return null;
        Picture picture = new Picture();
        Canvas canvas = picture.beginRecording(getWidth(), getHeight());
        try {
            return drawStrip(canvas) ? picture : null;
        } finally { picture.endRecording(); }
    }

    private boolean renderedIndicator(View v) {
        // StatusIconContainer positions overflow items outside its visible start edge.
        boolean shown = lock && v.getId() == mobileId ? mobileSlotVisible(v) : visible(v);
        return shown && v.getX() + v.getWidth() > indicators.getPaddingLeft() &&
                v.getX() < indicators.getWidth() - indicators.getPaddingRight();
    }

    private boolean mobileSlotVisible(View v) {
        if (!lock) return visible(v);
        // ColorOS hides the whole system icon group during doze and the first wake
        // frames. Each mobile slot still reports its own visibility and service.
        while (v != indicators) {
            if (v == null || v.getVisibility() != VISIBLE || v.getAlpha() <= .01f ||
                    v.getWidth() <= 0 || v.getHeight() <= 0 || !(v.getParent() instanceof View)) return false;
            v = (View) v.getParent();
        }
        return true;
    }

    private float nativeScale(View v) { return Math.min(1f, dp(15)/v.getHeight()); }
    private float stockWidth(View v) { return v.getWidth()*nativeScale(v) + dp(1); }

    private void drawNative(Canvas c, View v, float x) {
        int save = c.save();
        float scale = nativeScale(v);
        c.translate(x, cy - v.getHeight()*scale/2);
        c.scale(scale, scale);
        v.draw(c);
        c.restoreToCount(save);
    }

    private String mobileLabel(View v) {
        TextView type = v.findViewById(typeId), roaming = v.findViewById(roamingId);
        String label = mobileSlotVisible(type) ? type.getText().toString() : "";
        return mobileSlotVisible(roaming) ? (label.isEmpty() ? "" : label + " ") + roaming.getText() : label;
    }

    private int mobileLevel(View v) {
        int sub = (int) XposedHelpers.callMethod(v, "getSubId");
        if (sub < 0 || mobileSlotVisible(v.findViewById(typeImageId))) return -1;
        Radio r = radios.get(sub);
        if (r == null) {
            r = new Radio(sub);
            radios.put(sub, r);
            Radio added = r;
            post(() -> { if (isAttachedToWindow() && radios.get(sub) == added) added.start(); });
        }
        return r.service && r.level >= 0 ? r.level : -1;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // A SIM can be replaced without recreating the bar. Release callbacks whose
        // subscription disappeared from SystemUI's collection of mobile slots.
        radios.entrySet().removeIf(entry -> {
            for (int i=0; i<indicators.getChildCount(); i++) {
                View v = indicators.getChildAt(i);
                if (v.getId() == mobileId && (int) XposedHelpers.callMethod(v, "getSubId") == entry.getKey())
                    return false;
            }
            entry.getValue().stop();
            return true;
        });
    }

    private float mobileWidth(View v) {
        if (mobileLevel(v) < 0) return stockWidth(v);
        paint.setTextSize(dp(10));
        return dp(20) + paint.measureText(mobileLabel(v)) + dp(4);
    }

    private float mobile(Canvas canvas, View v, float x) {
        int level = mobileLevel(v);
        if (level < 0) { drawNative(canvas, v, x); return stockWidth(v); }
        float bottom = cy + dp(5.5f);
        for (int i=0; i<5; i++) {
            paint.setColor(ink);
            if (level == 0 || i > level) paint.setAlpha((ink >>> 24)/4);
            float left = x + dp(i * 3.5f);
            canvas.drawRect(left, bottom-dp(3+2*i), left+dp(2.4f), bottom, paint);
        }
        return dp(20) + text(canvas, mobileLabel(v), x+dp(20), 10) + dp(4);
    }

    private final class Radio extends TelephonyCallback implements TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.ServiceStateListener {
        final TelephonyManager phone;
        boolean registered, service;
        int level = -1;
        Radio(int sub) {
            phone = getContext().getSystemService(TelephonyManager.class).createForSubscriptionId(sub);
        }
        void start() {
            try {
                phone.registerTelephonyCallback(getContext().getMainExecutor(), this);
                registered = true;
            } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
                // The platform's live mobile view carries the service indicators in this case.
            }
        }
        void stop() { if (registered) phone.unregisterTelephonyCallback(this); }
        @Override public void onSignalStrengthsChanged(SignalStrength ss) { level = ss.getLevel(); invalidate(); }
        @Override public void onServiceStateChanged(ServiceState s) {
            service = s.getState() == ServiceState.STATE_IN_SERVICE;
            invalidate();
        }
    }

    private void drawNotifications(Canvas canvas, ViewGroup row, float x, float end) {
        for (int i=0; i<row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!(v instanceof ImageView) || !visible(v)) continue;
            int state = (int) XposedHelpers.callMethod(v, "getVisibleState");
            if (state == 2) continue;
            if (x + dp(13) > end || state == 1) {
                if (x+dp(3) <= end) { paint.setColor(ink); canvas.drawCircle(x+dp(1.5f), cy, dp(1.5f), paint); }
                break;
            }
            Mark mark = notificationMark((ImageView) v);
            paint.setColor(ink);
            if (mark.mask != null) {
                markBounds.set(x, cy-dp(6.5f), x+dp(13), cy+dp(6.5f));
                canvas.drawBitmap(mark.mask, null, markBounds, paint);
            } else {
                // The app supplied no drawable detail. Keep its place in the notification row.
                canvas.drawCircle(x+dp(6.5f), cy, dp(2), paint);
            }
            x += dp(16);
        }
    }

    private static final class Mark {
        final Icon source;
        final Drawable stock;
        final Bitmap mask;
        Mark(Icon source, Drawable stock, Bitmap mask) {
            this.source = source; this.stock = stock; this.mask = mask;
        }
    }

    private Mark notificationMark(ImageView v) {
        StatusBarNotification n = (StatusBarNotification) XposedHelpers.callMethod(v, "getNotification");
        Icon icon = n == null ? null : n.getNotification().getSmallIcon();
        Drawable stockIcon = v.getDrawable();
        Mark prev = marks.get(v);
        if (prev != null && prev.source == icon && prev.stock == stockIcon) return prev;
        Bitmap mask = null;
        if (icon != null) {
            try {
                Drawable small = (Drawable) XposedHelpers.callMethod(icon, "loadDrawableAsUser", getContext(), n.getUserId());
                mask = NotificationMark.from(small, getResources());
            } catch (RuntimeException | XposedHelpers.InvocationTargetError ignored) {
                // A profile or its package can disappear during a notification update.
            }
        }
        if (mask == null) mask = NotificationMark.from(stockIcon, getResources());
        Mark mark = new Mark(icon, stockIcon, mask);
        marks.put(v, mark);
        return mark;
    }

    private void drawBattery(Canvas c, float x) {
        float top = cy-dp(5), bottom = cy+dp(5), end = x+dp(19);
        paint.setColor(ink);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        c.drawRect(x+dp(.5f), top, end, bottom, paint);
        paint.setStyle(Paint.Style.FILL);
        c.drawRect(end+dp(1), cy-dp(2), end+dp(2.5f), cy+dp(2), paint);
        if (charging) {
            bolt.reset();
            bolt.moveTo(x+dp(11),top+dp(.6f));
            bolt.lineTo(x+dp(6.8f),cy+dp(1));
            bolt.lineTo(x+dp(9.5f),cy+dp(1));
            bolt.lineTo(x+dp(8.6f),bottom-dp(.6f));
            bolt.lineTo(x+dp(13),cy-dp(1));
            bolt.lineTo(x+dp(10.1f),cy-dp(1));
            bolt.close();
            c.drawPath(bolt,paint);
        } else {
            c.drawRect(x+dp(2),top+dp(1.5f),x+dp(2)+dp(15.5f)*percentage/100f,bottom-dp(1.5f),paint);
        }
    }
}
