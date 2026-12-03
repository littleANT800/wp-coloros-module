package rocks.gorjan.gokiwp.turnstile;

import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.Choreographer;
import android.view.MotionEvent;

/** One status-bar touch stream. Replay its latest position if the activity starts late. */
final class PanelPull {
    static final String EXTRA = "rocks.gorjan.gokiwp.PANEL_PULL";
    private Messenger panel;
    private int phase = MotionEvent.ACTION_MOVE;
    private int screenY;
    private int velocityY;
    private boolean scheduled;
    private final Choreographer.FrameCallback frame = time -> {
        scheduled = false;
        send();
    };
    final Messenger source = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
        if (msg.replyTo != null) {
            panel = msg.replyTo;
            send();
        }
        return true;
    }));

    void move(float y) {
        screenY = Math.round(y);
        if (panel != null && !scheduled) {
            scheduled = true;
            Choreographer.getInstance().postFrameCallback(frame);
        }
    }

    void end(int action, float y, float speed) {
        if (scheduled) Choreographer.getInstance().removeFrameCallback(frame);
        scheduled = false;
        phase = action;
        screenY = Math.round(y);
        velocityY = Math.round(speed);
        send();
    }

    private void send() {
        if (panel == null) return;
        try {
            panel.send(Message.obtain(null, phase, screenY, velocityY));
        } catch (RemoteException ignored) {
            panel = null;
        }
    }
}
