package app.emimeter;

/*
 * Magnetic field page, using the phone's magnetometer (3 axes, in µT).
 * The sensor only samples at roughly 50..500 Hz depending on the phone, so this
 * shows the strong low-frequency field around a motor: the permanent magnets,
 * the cables and the motor currents at low speed. Switching noise (kHz) is far
 * too fast for it, use the Spectrum page for that.
 *
 *  AC field   = RMS of the change of the field vector over the last second
 *  Change     = |B - B_zero| since the Zero button was pressed (away from the motor)
 *  Total      = |B|, the earth's field is about 25..65 µT
 */

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import android.view.View;

public class MagView extends View implements SensorEventListener {

    static final int RING = 4096;
    static final long WINDOW_NS = 1_000_000_000L;   // statistics over the last second
    static final int HIST = 300;                     // history points (one per 50 ms = 15 s)

    final SensorManager sm;
    Sensor sensor;
    boolean uncalibrated;
    float maxRange;

    // samples (guarded by "this")
    final long[] ts = new long[RING];
    final float[] bx = new float[RING], by = new float[RING], bz = new float[RING];
    int head, count;

    float[] zero;                    // reference vector, null = not set
    float maxAc, maxChange;
    float ac, change, total, rate;
    boolean saturated;
    final float[] histAc = new float[HIST], histChange = new float[HIST];
    int histHead;
    long lastHist;

    final float density;
    final Paint big = new Paint(), label = new Paint(), small = new Paint(), grid = new Paint(),
            barBg = new Paint(), barFg = new Paint(), traceAc = new Paint(), traceCh = new Paint(),
            warn = new Paint(), mark = new Paint();
    final Path path = new Path();

    public MagView(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        sensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED);
        uncalibrated = sensor != null;
        if (sensor == null) sensor = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        if (sensor != null) maxRange = sensor.getMaximumRange();

        big.setColor(Color.WHITE);
        big.setTextSize(40 * density);
        big.setAntiAlias(true);
        big.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        label.setColor(Color.rgb(170, 170, 170));
        label.setTextSize(15 * density);
        label.setAntiAlias(true);
        small.setColor(Color.rgb(130, 130, 130));
        small.setTextSize(12 * density);
        small.setAntiAlias(true);
        grid.setColor(Color.rgb(60, 60, 60));
        barBg.setColor(Color.rgb(45, 45, 45));
        barFg.setColor(Color.rgb(79, 195, 247));
        traceAc.setColor(Color.rgb(79, 195, 247));
        traceAc.setStyle(Paint.Style.STROKE);
        traceAc.setStrokeWidth(2 * density);
        traceAc.setAntiAlias(true);
        traceCh.setColor(Color.rgb(255, 152, 0));
        traceCh.setStyle(Paint.Style.STROKE);
        traceCh.setStrokeWidth(2 * density);
        traceCh.setAntiAlias(true);
        mark.setColor(Color.rgb(255, 152, 0));
        warn.setColor(Color.rgb(255, 82, 82));
        warn.setTextSize(15 * density);
        warn.setAntiAlias(true);
        warn.setTypeface(Typeface.DEFAULT_BOLD);
    }

    void start() {
        if (sensor != null) sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST);
        postInvalidateOnAnimation();
    }

    void stop() {
        sm.unregisterListener(this);
    }

    synchronized void setZero() {
        if (count == 0) return;
        int i = (head - 1 + RING) % RING;
        zero = new float[]{bx[i], by[i], bz[i]};
        maxChange = 0;
    }

    synchronized void resetMax() {
        maxAc = 0;
        maxChange = 0;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        float x = e.values[0], y = e.values[1], z = e.values[2];
        if (uncalibrated) { x -= e.values[3]; y -= e.values[4]; z -= e.values[5]; }
        synchronized (this) {
            ts[head] = e.timestamp;
            bx[head] = x; by[head] = y; bz[head] = z;
            head = (head + 1) % RING;
            if (count < RING) count++;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor s, int a) {
    }

    synchronized void compute() {
        if (count < 2) return;
        int last = (head - 1 + RING) % RING;
        long tEnd = ts[last];
        int n = 0;
        double mx = 0, my = 0, mz = 0;
        long tFirst = tEnd;
        for (int j = 0; j < count; j++) {
            int i = (last - j + RING) % RING;
            if (tEnd - ts[i] > WINDOW_NS) break;
            mx += bx[i]; my += by[i]; mz += bz[i];
            tFirst = ts[i];
            n++;
        }
        mx /= n; my /= n; mz /= n;
        double sq = 0;
        boolean sat = false;
        float lim = maxRange * 0.97f;
        for (int j = 0; j < n; j++) {
            int i = (last - j + RING) % RING;
            double dx = bx[i] - mx, dy = by[i] - my, dz = bz[i] - mz;
            sq += dx * dx + dy * dy + dz * dz;
            if (maxRange > 0 && (Math.abs(bx[i]) > lim || Math.abs(by[i]) > lim || Math.abs(bz[i]) > lim))
                sat = true;
        }
        ac = (float) Math.sqrt(sq / n);
        rate = n > 1 ? (n - 1) * 1e9f / (tEnd - tFirst) : 0;
        total = (float) Math.sqrt(bx[last] * bx[last] + by[last] * by[last] + bz[last] * bz[last]);
        if (zero != null) {
            float dx = bx[last] - zero[0], dy = by[last] - zero[1], dz = bz[last] - zero[2];
            change = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        } else change = 0;
        saturated = sat;
        // ignore the first second after start, while the window fills
        if (tEnd - ts[(head - count + RING) % RING] > WINDOW_NS) maxAc = Math.max(maxAc, ac);
        maxChange = Math.max(maxChange, change);

        long now = SystemClock.uptimeMillis();
        if (now - lastHist >= 50) {
            lastHist = now;
            histAc[histHead] = ac;
            histChange[histHead] = change;
            histHead = (histHead + 1) % HIST;
        }
    }

    static String fmt(float v) {
        if (v < 10) return String.format("%.2f", v);
        if (v < 100) return String.format("%.1f", v);
        return String.format("%.0f", v);
    }

    /** log scale 0.01 µT .. 10 mT -> 0..1 */
    static float logPos(float v) {
        if (v <= 0.01f) return 0;
        return (float) Math.min(1, Math.log10(v / 0.01f) / 6);
    }

    @Override
    protected void onDraw(Canvas cv) {
        compute();
        float d = density, W = getWidth(), pad = 14 * d;
        float y = 8 * d;

        if (sensor == null) {
            cv.drawText("This phone has no magnetometer.", pad, 40 * d, label);
            return;
        }

        float acV, chV, totV, rt, mAc, mCh;
        boolean sat, hasZero;
        synchronized (this) {
            acV = ac; chV = change; totV = total; rt = rate; mAc = maxAc; mCh = maxChange;
            sat = saturated; hasZero = zero != null;
        }

        // AC field
        y += 22 * d;
        cv.drawText("AC field (variation, last 1 s)", pad, y, label);
        y += 44 * d;
        cv.drawText(fmt(acV) + " µT", pad, y, big);
        small.setTextAlign(Paint.Align.RIGHT);
        cv.drawText("max " + fmt(mAc) + " µT", W - pad, y, small);
        small.setTextAlign(Paint.Align.LEFT);
        y += 10 * d;
        drawBar(cv, pad, y, W - 2 * pad, 14 * d, acV, mAc);
        y += 30 * d;

        // Change since zero
        cv.drawText(hasZero ? "Change since Zero" : "Change since Zero (press Zero away from the motor)",
                pad, y, label);
        y += 44 * d;
        big.setColor(Color.rgb(255, 183, 77));
        cv.drawText(hasZero ? fmt(chV) + " µT" : "--", pad, y, big);
        big.setColor(Color.WHITE);
        if (hasZero) {
            small.setTextAlign(Paint.Align.RIGHT);
            cv.drawText("max " + fmt(mCh) + " µT", W - pad, y, small);
            small.setTextAlign(Paint.Align.LEFT);
        }
        y += 10 * d;
        drawBar(cv, pad, y, W - 2 * pad, 14 * d, chV, mCh);
        y += 34 * d;

        cv.drawText(String.format("Total |B| %s µT    %.0f samples/s", fmt(totV), rt), pad, y, label);
        y += 18 * d;
        cv.drawText((uncalibrated ? "uncalibrated sensor" : "calibrated sensor")
                + String.format(", range ±%.0f µT", maxRange), pad, y, small);
        if (sat) {
            y += 22 * d;
            cv.drawText("SENSOR SATURATED - move the phone further away", pad, y, warn);
        }
        y += 24 * d;

        // History graph (15 s), log scale
        float gTop = y, gBottom = getHeight() - 8 * d, gH = gBottom - gTop;
        if (gH > 60 * d) {
            float gw = W - 2 * pad;
            for (float v : new float[]{0.1f, 1, 10, 100, 1000}) {
                float gy = gBottom - logPos(v) * gH;
                cv.drawLine(pad, gy, W - pad, gy, grid);
                cv.drawText((v < 1 ? "0.1" : String.valueOf((int) v)) + " µT", pad + 2 * d, gy - 3 * d, small);
            }
            cv.drawText("last 15 s:  blue = AC, orange = change", pad, gTop + 12 * d, small);
            synchronized (this) {
                drawHist(cv, histAc, pad, gw, gBottom, gH, traceAc);
                if (hasZero) drawHist(cv, histChange, pad, gw, gBottom, gH, traceCh);
            }
        }
        postInvalidateOnAnimation();
    }

    void drawBar(Canvas cv, float x, float y, float w, float h, float v, float max) {
        cv.drawRoundRect(new RectF(x, y, x + w, y + h), h / 2, h / 2, barBg);
        float p = logPos(v);
        if (p > 0) cv.drawRoundRect(new RectF(x, y, x + Math.max(h, w * p), y + h), h / 2, h / 2, barFg);
        float mp = logPos(max);
        if (mp > 0) cv.drawRect(x + w * mp - 1.5f * density, y - 3 * density, x + w * mp + 1.5f * density,
                y + h + 3 * density, mark);
        for (int i = 0; i <= 6; i++) {                 // decade ticks: 0.01 .. 10000 µT
            float tx = x + w * i / 6f;
            cv.drawLine(tx, y + h, tx, y + h + 4 * density, grid);
        }
    }

    void drawHist(Canvas cv, float[] hist, float x, float w, float bottom, float h, Paint p) {
        path.reset();
        for (int i = 0; i < HIST; i++) {
            float v = hist[(histHead + i) % HIST];
            float px = x + w * i / (HIST - 1f), py = bottom - logPos(v) * h;
            if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
        }
        cv.drawPath(path, p);
    }
}
