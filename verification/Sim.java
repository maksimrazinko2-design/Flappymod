import java.util.*;

/**
 * Closed-loop simulation with ASSUMED Flappy-like physics (not the real game).
 * Purpose: compare controller configurations under pipeline latency and detector misses.
 */
public class Sim {
    static final double H = 1170, G_ACC = 900, JUMP_V = 420; // px, px/s^2, px/s (assumed)
    static final double GAP_H = 230, PIPE_PERIOD_S = 1.6, BIRD_X_TIME_OFFSET = 0;

    static final class Result { boolean died; int pipesPassed; }

    static Result run(long seed, int latencyMs, double missRate, long multiplier, boolean dropSafety) {
        Random rnd = new Random(seed);
        int durationMs = 60_000;
        int pipes = (int) (durationMs / (PIPE_PERIOD_S * 1000)) + 2;
        double[] gapCenter = new double[pipes];
        double c = 500;
        for (int i = 0; i < pipes; i++) { c = Math.max(330, Math.min(H - 330, c + (rnd.nextDouble() - 0.5) * 600)); gapCenter[i] = c; }

        int D = (int) Math.round(latencyMs * 0.4), Gd = latencyMs - D; // capture part vs gesture part
        double[] y = new double[durationMs + 1];
        double[] v = new double[durationMs + 1];
        // Pending taps: tap decided at time t takes effect at t+Gd
        TreeMap<Integer, Boolean> tapEffect = new TreeMap<>();
        FlightControlPolicy pol = new FlightControlPolicy(multiplier);

        y[0] = 500; v[0] = 0;
        Result res = new Result();
        int passed = 0;
        int nextPipe = 0;
        for (int t = 0; t < durationMs; t++) {
            // apply tap effects scheduled for this ms
            boolean jump = tapEffect.containsKey(t);
            if (jump) { v[t] = -JUMP_V; }
            // physics
            double vNext = v[t] + G_ACC * 0.001;
            double yNext = y[t] + vNext * 0.001;
            if (yNext < 0) { yNext = 0; vNext = 0; }
            y[t + 1] = yNext; v[t + 1] = vNext;
            if (yNext >= H) { res.died = true; break; }

            // pipe check at pipe time (bird passes x at pipe time)
            while (nextPipe < pipes && t >= (int) ((nextPipe + 1) * PIPE_PERIOD_S * 1000)) {
                double top = gapCenter[nextPipe] - GAP_H / 2, bot = gapCenter[nextPipe] + GAP_H / 2;
                double by = y[t + 1];
                if (by < top || by > bot) { res.died = true; break; }
                passed++; nextPipe++;
            }
            if (res.died) break;

            // frame sample every 33 ms, delayed by D (capture latency)
            if (t % 33 == 0 && t - D >= 0) {
                int ct = t - D;
                boolean tap;
                int pipeIdx = (int) Math.floor(ct / (PIPE_PERIOD_S * 1000)) ; // gap for the pipe currently ahead
                if (pipeIdx >= pipes) pipeIdx = pipes - 1;
                double gTop = gapCenter[pipeIdx] - GAP_H / 2, gBot = gapCenter[pipeIdx] + GAP_H / 2;
                double birdRef = y[ct] + 0; // reference point
                long nowMs = t;
                boolean miss = rnd.nextDouble() < missRate;
                if (miss) {
                    tap = pol.onMiss(nowMs, latencyMs, 140L).tap;
                } else {
                    double safeMargin = (gBot - gTop) * 0.12;
                    tap = pol.onDetection((float) birdRef, (float) (gapCenter[pipeIdx]), ct, latencyMs, 140L, true,
                                          (float) (gTop + safeMargin), (float) (gBot - safeMargin)).tap;
                }
                if (tap && !pol.isDisarmed()) tapEffect.put(t + Gd, true);
                if (pol.isDisarmed()) { /* autopilot off: no further taps */ }
            }
        }
        res.pipesPassed = passed;
        return res;
    }

    public static void main(String[] args) {
        int seeds = 200;
        System.out.println("latencyMs missRate mult | survival  meanPipes  (assumed physics, 60s runs, n=" + seeds + ")");
        for (int lat : new int[]{60, 120, 180, 240, 300}) {
            for (double miss : new double[]{0.0, 0.05, 0.15}) {
                for (long mult : new long[]{1, 2, 3}) {
                    int surv = 0; long pipesSum = 0;
                    for (int s = 0; s < seeds; s++) {
                        Result r = run(1000 + s, lat, miss, mult, false);
                        if (!r.died) surv++;
                        pipesSum += r.pipesPassed;
                    }
                    System.out.printf("%9d %8.2f %4d | %7.2f%%  %9.1f%n", lat, miss, mult, 100.0 * surv / seeds, pipesSum / (double) seeds);
                }
            }
        }
    }
}
