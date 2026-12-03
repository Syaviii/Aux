package com.sya.tube.car;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import com.thekirankumar.youtubeauto2.R;

/**
 * Aux's loading spinner: a white arc that turns and grows and shrinks the way YouTube's does, on a faint ring over a dark
 * disc so it reads on any frame of video. It only animates while it is on screen
 */
public final class AuxSpinner extends View {
    private static final long TURN_MS = 1400, SWEEP_MS = 1300;
    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG), track = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final long started = SystemClock.uptimeMillis();

    public AuxSpinner(Context context) { this(context, null); }

    public AuxSpinner(Context context, AttributeSet attrs) {
        super(context, attrs);
        disc.setColor(0x99000000);
        track.setStyle(Paint.Style.STROKE);
        track.setColor(0x33FFFFFF);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(context.getColor(R.color.tube_on_surface));
        setContentDescription("Loading video");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** A spinner sized for the car screen, 64dp across */
    public static AuxSpinner create(Context context) {
        AuxSpinner spinner = new AuxSpinner(context);
        spinner.setMinimumWidth(CarStyle.dp(context, 64));
        spinner.setMinimumHeight(CarStyle.dp(context, 64));
        return spinner;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int size = Math.max(getSuggestedMinimumWidth(), CarStyle.dp(getContext(), 48));
        setMeasuredDimension(resolveSize(size, widthSpec), resolveSize(size, heightSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth(), getHeight());
        float stroke = size * 0.075f;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        canvas.drawCircle(cx, cy, size / 2f, disc);
        float radius = size / 2f - size * 0.2f;
        bounds.set(cx - radius, cy - radius, cx + radius, cy + radius);
        track.setStrokeWidth(stroke);
        arc.setStrokeWidth(stroke);
        canvas.drawOval(bounds, track);
        long t = SystemClock.uptimeMillis() - started;
        float turn = (t % TURN_MS) * 360f / TURN_MS;
        // The arc grows to most of the ring and shrinks back, its tail catching up with its head
        long cycle = t / (SWEEP_MS * 2);
        double phase = (t % (SWEEP_MS * 2)) / (double) SWEEP_MS;
        float ease = (float) ((1 - Math.cos(Math.PI * (phase < 1 ? phase : phase - 1))) / 2);
        float sweep = phase < 1 ? 24 + 246 * ease : 270 - 246 * ease;
        float tail = phase < 1 ? 0 : 246 * ease;
        canvas.drawArc(bounds, (turn + (cycle % 360) * 246 + tail - 90) % 360, sweep, false, arc);
        if (isShown()) postInvalidateOnAnimation();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility == VISIBLE) postInvalidateOnAnimation();
    }
}
