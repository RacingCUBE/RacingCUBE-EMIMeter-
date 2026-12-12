package app.emimeter;

/*
 * EMI Meter - two pages:
 *  Magnetic  : the phone's magnetometer, low-frequency magnetic field in µT (MagView)
 *  Spectrum  : audio-band spectrum 20 Hz .. 24 kHz from the mic or a pickup coil (SpectrumView)
 * Only the sensor of the page that is shown runs.
 */

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

public class MainActivity extends Activity {

    static final int REQ_MIC = 1;

    MagView mag;
    SpectrumView spec;
    View magPage, specPage;
    Button tabMag, tabSpec, freeze, maxBtn;
    boolean specShown, resumed;

    static final String HELP_MAG =
            "Uses the phone's built-in magnetometer (compass sensor).\n\n"
            + "Press Zero with the phone away from the motor, then move it towards the motor "
            + "and its cables.\n\n"
            + "AC field: how much the field varies within the last second (motor currents, "
            + "rotating magnets).\nChange since Zero: the static field from magnets and DC currents.\n\n"
            + "The sensor samples only about 50-500 times per second, so it sees low-frequency "
            + "fields only. The kHz switching noise of servo drives needs the Spectrum page.\n\n"
            + "The sensor sits near the top of the phone. Readings are relative: good for "
            + "comparing places, shielding and cable routing, not a certified measurement.";

    static final String HELP_SPEC =
            "Spectrum of the audio input, 20 Hz to 24 kHz, in dBFS (0 dB = loudest possible).\n\n"
            + "Built-in mic: shows the acoustic whine of motors and drives. The PWM switching "
            + "frequency of a servo drive (typically 4-16 kHz) usually shows as a sharp peak.\n\n"
            + "Pickup coil: a small coil (e.g. a 1-10 mH inductor) on a headset plug or a USB-C "
            + "audio adapter picks up the magnetic field itself. If the phone does not detect it "
            + "as a microphone, add about 1-2 kΩ in series with the coil.\n\n"
            + "Peaks: the strongest lines are listed and numbered. Touch the graph to read "
            + "frequency and level.\n\nRF interference above 24 kHz (conducted / radiated EMI, "
            + "150 kHz - 1 GHz) cannot be measured with a phone.";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int pad = Math.round(8 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(24, 24, 24));

        LinearLayout tabs = new LinearLayout(this);
        tabMag = button("Magnetic", v -> showSpectrum(false));
        tabSpec = button("Spectrum", v -> showSpectrum(true));
        tabs.addView(tabMag, weight());
        tabs.addView(tabSpec, weight());
        root.addView(tabs);

        FrameLayout pages = new FrameLayout(this);
        root.addView(pages, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Magnetic page
        mag = new MagView(this);
        LinearLayout mp = new LinearLayout(this);
        mp.setOrientation(LinearLayout.VERTICAL);
        mp.addView(mag, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout mb = new LinearLayout(this);
        mb.setPadding(pad, 0, pad, pad);
        mb.addView(button("Zero", v -> mag.setZero()), weight());
        mb.addView(button("Reset max", v -> mag.resetMax()), weight());
        mb.addView(button("Help", v -> help("Magnetic", HELP_MAG)), weight());
        mp.addView(mb);
        magPage = mp;
        pages.addView(magPage);

        // Spectrum page
        spec = new SpectrumView(this);
        LinearLayout sp = new LinearLayout(this);
        sp.setOrientation(LinearLayout.VERTICAL);
        sp.addView(spec, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout sb = new LinearLayout(this);
        sb.setPadding(pad, 0, pad, pad);
        freeze = button("Freeze", v -> {
            spec.frozen = !spec.frozen;
            freeze.setText(spec.frozen ? "Run" : "Freeze");
            spec.invalidate();
        });
        maxBtn = button("Max: on", v -> {
            spec.showMax = !spec.showMax;
            maxBtn.setText(spec.showMax ? "Max: on" : "Max: off");
            spec.invalidate();
        });
        sb.addView(freeze, weight());
        sb.addView(maxBtn, weight());
        sb.addView(button("Clear", v -> { spec.clearMax(); spec.invalidate(); }), weight());
        sb.addView(button("Help", v -> help("Spectrum", HELP_SPEC)), weight());
        sp.addView(sb);
        specPage = sp;
        pages.addView(specPage);

        setContentView(root);
        specShown = getSharedPreferences("emi", MODE_PRIVATE).getBoolean("spectrum", false);
        showSpectrum(specShown);
    }

    Button button(String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    void help(String title, String msg) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show();
    }

    void showSpectrum(boolean s) {
        specShown = s;
        getSharedPreferences("emi", MODE_PRIVATE).edit().putBoolean("spectrum", s).apply();
        magPage.setVisibility(s ? View.GONE : View.VISIBLE);
        specPage.setVisibility(s ? View.VISIBLE : View.GONE);
        tabMag.setTextColor(s ? Color.GRAY : Color.rgb(79, 195, 247));
        tabSpec.setTextColor(s ? Color.rgb(79, 195, 247) : Color.GRAY);
        if (resumed) startCurrent();
    }

    void startCurrent() {
        if (specShown) {
            mag.stop();
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                spec.start();
            else
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        } else {
            spec.stop();
            mag.start();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_MIC && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED
                && resumed && specShown)
            spec.start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        startCurrent();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        mag.stop();
        spec.stop();
    }
}
