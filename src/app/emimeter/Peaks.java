package app.emimeter;

import java.util.ArrayList;
import java.util.Arrays;

final class Peaks {
    /** Strongest distinct peaks: local maxima well above the median noise floor. */
    static ArrayList<float[]> find(float[] s, int sr, int N, float F_MIN, int count) {
        float[] sorted = s.clone();
        Arrays.sort(sorted);
        float floor = sorted[sorted.length / 2];
        ArrayList<float[]> cand = new ArrayList<>();
        int kMin = Math.max(3, Math.round(F_MIN * N / sr));
        for (int k = kMin; k < s.length - 3; k++) {
            float v = s[k];
            if (v < floor + 15) continue;
            boolean isMax = true;
            for (int j = -3; j <= 3 && isMax; j++) if (j != 0 && s[k + j] > v) isMax = false;
            if (!isMax) continue;
            float a = s[k - 1], b = v, c = s[k + 1];
            float den = a - 2 * b + c;
            float p = den != 0 ? 0.5f * (a - c) / den : 0;
            cand.add(new float[]{(k + p) * sr / (float) N, v});
        }
        cand.sort((x, y) -> Float.compare(y[1], x[1]));
        ArrayList<float[]> out = new ArrayList<>();
        for (float[] c : cand) {
            boolean near = false;
            for (float[] o : out) if (Math.abs(o[0] - c[0]) < Math.max(30, o[0] * 0.03f)) near = true;
            if (!near) out.add(c);
            if (out.size() == count) break;
        }
        return out;
    }

}
