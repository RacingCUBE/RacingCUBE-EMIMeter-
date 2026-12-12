package app.emimeter;

/*
 * Audio-band spectrum analyser (20 Hz .. sample rate / 2, normally 24 kHz).
 * Input is whatever Android records from: the built-in microphone (hears the
 * acoustic whine of a servo drive's PWM) or a pickup coil plugged into the
 * headset jack / USB-C audio adapter (picks up the magnetic field directly).
 * Levels are dBFS (0 dB = full-scale sine): relative, not calibrated.
 */

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Arrays;

public class SpectrumView extends View {

    static final int N = 4096;          // FFT size (~11.7 Hz per bin at 48 kHz)
    static final int HOP = 2048;        // 50 % overlap, ~23 spectra per second
    static final float DB_MIN = -130, DB_MAX = 0;
    static final float F_MIN = 20;

    // Shared between the audio thread and the UI (guarded by "this").
    final float[] avg = new float[N / 2];
    final float[] maxHold = new float[N / 2];
    float levelDb = -140, lowBandDb = -140, highBandDb = -140;
    int sampleRate = 48000;
    String sourceName = "", inputName = "";
    String error;

    boolean frozen, showMax = true;
    float cursorX = -1;

    volatile boolean running;
    Thread thread;
    final float density;
    final Paint grid = new Paint(), text = new Paint(), fill = new Paint(), line = new Paint(),
            maxLine = new Paint(), peakText = new Paint(), cursor = new Paint();
    final Path path = new Path();

    public SpectrumView(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        grid.setColor(Color.rgb(60, 60, 60));
        grid.setStrokeWidth(1);
        text.setColor(Color.rgb(150, 150, 150));
        text.setTextSize(11 * density);
        text.setAntiAlias(true);
        fill.setColor(Color.argb(90, 79, 195, 247));
        fill.setStyle(Paint.Style.FILL);
        line.setColor(Color.rgb(79, 195, 247));
        line.setStrokeWidth(1.5f * density);
        line.setStyle(Paint.Style.STROKE);
        line.setAntiAlias(true);
        maxLine.setColor(Color.rgb(255, 152, 0));
        maxLine.setStrokeWidth(1f * density);
        maxLine.setStyle(Paint.Style.STROKE);
        maxLine.setAntiAlias(true);
        peakText.setColor(Color.WHITE);
        peakText.setTextSize(13 * density);
        peakText.setAntiAlias(true);
        peakText.setTypeface(Typeface.MONOSPACE);
        cursor.setColor(Color.rgb(255, 235, 59));
        cursor.setStrokeWidth(1.5f * density);
        cursor.setTextSize(13 * density);
        cursor.setAntiAlias(true);
        clearMax();
    }

    synchronized void clearMax() {
        Arrays.fill(maxHold, -200);
        Arrays.fill(avg, -200);
    }

    // ---------------------------------------------------------------- audio

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::audioLoop, "spectrum");
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) {
            try { thread.join(500); } catch (InterruptedException ignored) { }
            thread = null;
        }
    }

    AudioRecord open() {
        AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        ArrayList<Integer> sources = new ArrayList<>();
        // UNPROCESSED = no noise suppression / AGC / high-pass, best for measuring.
        if (Build.VERSION.SDK_INT >= 24
                && "true".equals(am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)))
            sources.add(MediaRecorder.AudioSource.UNPROCESSED);
        sources.add(MediaRecorder.AudioSource.VOICE_RECOGNITION);
        sources.add(MediaRecorder.AudioSource.MIC);
        for (int src : sources) {
            for (int sr : new int[]{48000, 44100}) {
                int min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                AudioRecord r;
                try {
                    r = new AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, Math.max(min, N * 4));
                } catch (Exception e) {
                    continue;
                }
                if (r.getState() == AudioRecord.STATE_INITIALIZED) {
                    synchronized (this) {
                        sampleRate = r.getSampleRate();
                        sourceName = src == MediaRecorder.AudioSource.UNPROCESSED ? "unprocessed"
                                : src == MediaRecorder.AudioSource.VOICE_RECOGNITION ? "voice-rec" : "mic";
                    }
                    return r;
                }
                r.release();
            }
        }
        return null;
    }

    String inputDevice() {
        AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        String found = "built-in mic";
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET) return "headset jack";
            if (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_ACCESSORY
                    || (Build.VERSION.SDK_INT >= 26 && t == AudioDeviceInfo.TYPE_USB_HEADSET))
                found = "USB audio";
        }
        return found;
    }

    void audioLoop() {
        AudioRecord rec = open();
        if (rec == null) {
            synchronized (this) { error = "Cannot open the microphone"; }
            postInvalidate();
            return;
        }
        synchronized (this) { error = null; inputName = inputDevice(); }
        FFT fft = new FFT(N);
        double[] win = new double[N], ring = new double[N], re = new double[N], im = new double[N];
        double winSum = 0;
        for (int i = 0; i < N; i++) {
            win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1));    // Hann
            winSum += win[i];
        }
        final double ENBW = 1.5;                                        // Hann noise bandwidth, bins
        short[] chunk = new short[HOP];
        float[] db = new float[N / 2];
        int frames = 0;
        rec.startRecording();
        try {
            while (running) {
                int got = 0;
                while (got < HOP && running) {
                    int r = rec.read(chunk, got, HOP - got);
                    if (r <= 0) break;
                    got += r;
                }
                if (got < HOP) break;
                System.arraycopy(ring, HOP, ring, 0, N - HOP);
                for (int i = 0; i < HOP; i++) ring[N - HOP + i] = chunk[i] / 32768.0;

                double sq = 0, mean = 0;
                for (int i = 0; i < N; i++) mean += ring[i];
                mean /= N;
                for (int i = 0; i < N; i++) {
                    double v = ring[i] - mean;
                    sq += v * v;
                    re[i] = v * win[i];
                    im[i] = 0;
                }
                fft.transform(re, im);

                int sr;
                synchronized (this) { sr = sampleRate; }
                int split = Math.round(1000f * N / sr);              // bin of 1 kHz
                double pLow = 0, pHigh = 0;
                for (int k = 0; k < N / 2; k++) {
                    double amp = 2 * Math.hypot(re[k], im[k]) / winSum; // sine peak amplitude, FS = 1
                    double p = amp * amp / 2 / ENBW;                     // power in this bin
                    if (k >= 1) { if (k < split) pLow += p; else pHigh += p; }
                    db[k] = (float) (20 * Math.log10(Math.max(amp, 1e-7)));
                }
                double rms = Math.sqrt(sq / N);
                if (++frames <= 2) continue;                           // ring not full yet

                if (!frozen) {
                    synchronized (this) {
                        for (int k = 0; k < N / 2; k++) {
                            avg[k] = avg[k] < -150 ? db[k] : avg[k] * 0.6f + db[k] * 0.4f;
                            if (avg[k] > maxHold[k]) maxHold[k] = avg[k];
                        }
                        levelDb = (float) (20 * Math.log10(Math.max(rms * Math.sqrt(2), 1e-7)));
                        lowBandDb = (float) (10 * Math.log10(Math.max(pLow * 2, 1e-14)));
                        highBandDb = (float) (10 * Math.log10(Math.max(pHigh * 2, 1e-14)));
                        if (frames % 25 == 0) inputName = inputDevice();
                    }
                    postInvalidate();
                }
            }
        } finally {
            rec.stop();
            rec.release();
        }
    }

    // ---------------------------------------------------------------- drawing

    float xOf(float f, float left, float w, float fMax) {
        return left + (float) (Math.log(f / F_MIN) / Math.log(fMax / F_MIN)) * w;
    }

    float fOf(float x, float left, float w, float fMax) {
        return (float) (F_MIN * Math.pow(fMax / F_MIN, (x - left) / w));
    }

    float yOf(float db, float top, float h) {
        db = Math.max(DB_MIN, Math.min(DB_MAX, db));
        return top + (DB_MAX - db) / (DB_MAX - DB_MIN) * h;
    }

    static String fmtHz(float f) {
        return f >= 1000 ? String.format("%.2f kHz", f / 1000) : String.format("%.0f Hz", f);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL)
            cursorX = -1;
        else
            cursorX = e.getX();
        invalidate();
        return true;
    }

    @Override
    protected void onDraw(Canvas cv) {
        float[] s, m;
        float lvl, lo, hi;
        int sr;
        String src, in, err;
        synchronized (this) {
            s = avg.clone();
            m = maxHold.clone();
            lvl = levelDb; lo = lowBandDb; hi = highBandDb;
            sr = sampleRate; src = sourceName; in = inputName; err = error;
        }
        float d = density;
        float W = getWidth(), H = getHeight();
        float left = 34 * d, right = W - 8 * d, top = 96 * d, bottom = H - 22 * d;
        float w = right - left, h = bottom - top;
        float fMax = sr / 2f;

        // Header: levels + peaks
        Paint big = new Paint(peakText);
        big.setTextSize(15 * d);
        cv.drawText(String.format("Total %6.1f dBFS", lvl), 8 * d, 18 * d, big);
        cv.drawText(String.format("<1 kHz %5.1f   >1 kHz %5.1f dB", lo, hi), 8 * d, 38 * d, peakText);
        text.setTextAlign(Paint.Align.RIGHT);
        cv.drawText("input: " + in, W - 8 * d, 16 * d, text);
        cv.drawText(sr + " Hz, " + src, W - 8 * d, 32 * d, text);
        if (frozen) {
            cursor.setTextAlign(Paint.Align.RIGHT);
            cv.drawText("FROZEN", W - 8 * d, 50 * d, cursor);
        }
        text.setTextAlign(Paint.Align.LEFT);
        if (err != null) {
            cv.drawText(err, left, top + 20 * d, peakText);
            return;
        }
        ArrayList<float[]> peaks = Peaks.find(s, sr, N, F_MIN, 4);
        StringBuilder sb = new StringBuilder("Peaks:");
        for (float[] p : peaks) sb.append("  ").append(fmtHz(p[0]));
        if (peaks.isEmpty()) sb.append("  none");
        cv.drawText(sb.toString(), 8 * d, 60 * d, peakText);
        if (!peaks.isEmpty())
            cv.drawText(String.format("strongest %.1f dB", peaks.get(0)[1]), 8 * d, 78 * d, text);

        // Grid
        text.setTextAlign(Paint.Align.RIGHT);
        for (float db = DB_MAX; db >= DB_MIN; db -= 20) {
            float y = yOf(db, top, h);
            cv.drawLine(left, y, right, y, grid);
            cv.drawText(String.valueOf((int) db), left - 3 * d, y + 4 * d, text);
        }
        text.setTextAlign(Paint.Align.CENTER);
        float[] marks = {50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};
        String[] labels = {"50", "100", "200", "500", "1k", "2k", "5k", "10k", "20k"};
        for (int i = 0; i < marks.length; i++) {
            if (marks[i] > fMax) break;
            float x = xOf(marks[i], left, w, fMax);
            cv.drawLine(x, top, x, bottom, grid);
            cv.drawText(labels[i], x, bottom + 14 * d, text);
        }
        text.setTextAlign(Paint.Align.LEFT);

        // Spectrum: one point per pixel column (max of the bins it covers)
        int kMin = Math.max(1, Math.round(F_MIN * N / sr));
        if (showMax) drawTrace(cv, m, sr, kMin, left, w, top, h, fMax, false);
        drawTrace(cv, s, sr, kMin, left, w, top, h, fMax, true);

        // Peak markers
        for (int i = 0; i < peaks.size(); i++) {
            float[] p = peaks.get(i);
            float x = xOf(p[0], left, w, fMax), y = yOf(p[1], top, h);
            cv.drawCircle(x, y, 3 * d, peakText);
            cv.drawText(String.valueOf(i + 1), x + 4 * d, y - 4 * d, peakText);
        }

        // Touch cursor
        if (cursorX >= left && cursorX <= right) {
            float f = fOf(cursorX, left, w, fMax);
            int k = Math.min(N / 2 - 1, Math.max(0, Math.round(f * N / sr)));
            cv.drawLine(cursorX, top, cursorX, bottom, cursor);
            cursor.setTextAlign(cursorX > W / 2 ? Paint.Align.RIGHT : Paint.Align.LEFT);
            float tx = cursorX + (cursorX > W / 2 ? -6 : 6) * d;
            cv.drawText(fmtHz(f), tx, top + 16 * d, cursor);
            cv.drawText(String.format("%.1f dB", s[k]), tx, top + 34 * d, cursor);
        }
    }

    void drawTrace(Canvas cv, float[] arr, int sr, int kMin, float left, float w, float top, float h,
                   float fMax, boolean filled) {
        path.reset();
        float bottom = top + h;
        boolean first = true;
        int k = kMin;
        for (int px = 0; px <= (int) w; px++) {
            float fEnd = fOf(left + px + 1, left, w, fMax);
            int kEnd = Math.min(N / 2 - 1, (int) (fEnd * N / sr));
            float v = -200;
            if (kEnd < k) {
                v = arr[Math.min(k, N / 2 - 1)];        // several pixels per bin
            } else {
                for (; k <= kEnd; k++) v = Math.max(v, arr[k]);
            }
            float x = left + px, y = yOf(v, top, h);
            if (first) {
                if (filled) { path.moveTo(x, bottom); path.lineTo(x, y); } else path.moveTo(x, y);
                first = false;
            } else path.lineTo(x, y);
        }
        if (filled) {
            path.lineTo(left + w, bottom);
            path.close();
            cv.drawPath(path, fill);
            // outline on top of the fill
            Path outline = new Path(path);
            cv.drawPath(outline, line);
        } else cv.drawPath(path, maxLine);
    }
}
