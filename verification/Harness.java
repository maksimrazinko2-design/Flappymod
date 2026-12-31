import java.util.*;

/** Mirrors the Kotlin unit tests one-to-one. */
public class Harness {
    static int passed = 0, failed = 0;
    static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); }
    }
    static void test(String name, Runnable r) {
        try { r.run(); System.out.println("  ok   " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL " + name + " -> " + t); }
    }

    // ---- PixelDetectorTest frame helper (w, h parameters, scaled rects) ----
    static int[] frame(boolean bird, boolean upper, boolean lower, int w, int h) {
        int[] p = new int[w * h];
        Arrays.fill(p, 0xff202020);
        float sx = w / 360f, sy = h / 600f;
        if (bird) rect(p, w, (int) (30 * sx), (int) (180 * sy), (int) (51 * sx), (int) (201 * sy), 0xffff0000);
        int cap = 0xff5fffff;
        if (upper) rect(p, w, (int) (190 * sx), (int) (120 * sy), (int) (270 * sx), (int) (144 * sy), cap);
        if (lower) rect(p, w, (int) (190 * sx), (int) (252 * sy), (int) (270 * sx), (int) (276 * sy), cap);
        return p;
    }
    static int[] frame360() { return frame(true, true, true, 360, 600); }
    static void rect(int[] p, int w, int x0, int y0, int x1, int y1, int color) {
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) p[y * w + x] = color;
    }

    public static void main(String[] args) {
        System.out.println("PixelDetectorTest");
        test("birdAndGapAreDetected", () -> {
            PixelDetector.Result r = PixelDetector.detect(frame360(), 360, 600, 40, 170, 200, 255, 0f, 1000L, null);
            check("nonNull", r != null);
            check("gapOrder", r.gapBottom > r.gapTop);
            check("notSingle", !r.usedSingleCap);
        });
        test("halfResolution540x1080SamplingPath", () -> {
            int[] p = frame(true, true, true, 540, 1080);
            check("step2", PixelDetector.samplingStep(540) == 2);
            PixelDetector.Result r = PixelDetector.detect(p, 540, 1080, 40, 170, 200, 255, 0f, 1000L, null);
            check("nonNull540", r != null);
            if (r != null) {
                check("gapOrder540", r.gapBottom > r.gapTop);
                check("notSingle540", !r.usedSingleCap);
            }
        });
        test("detectedBirdBelowPredictedTargetCanTriggerTap", () -> {
            PixelDetector.Result r = PixelDetector.detect(frame360(), 360, 600, 40, 170, 200, 255, 0f, 1000L, null);
            check("nonNull", r != null);
            FlightControlPolicy pol = new FlightControlPolicy();
            check("tap", pol.onDetection(r.birdReferenceY, r.targetY, 1000L, 140L, 140L, true).tap);
        });
        test("missingBirdIsAMiss", () ->
            check("null", PixelDetector.detect(frame(false, true, true, 360, 600), 360, 600, 40, 170, 200, 255, 0f, 1000L, null) == null));
        test("magentaOverlayOutlineDoesNotPassBirdMask", () -> {
            int[] p = frame(false, true, true, 360, 600);
            rect(p, 360, 30, 180, 51, 201, 0xffff00ff);
            check("null", PixelDetector.detect(p, 360, 600, 40, 170, 200, 255, 0f, 1000L, null) == null);
        });
        test("pureCyanOverlayColorDoesNotPassCapMask", () -> {
            int[] p = frame360();
            rect(p, 360, 190, 120, 270, 144, 0xff00ffff);
            rect(p, 360, 190, 252, 270, 276, 0xff00ffff);
            check("null", PixelDetector.detect(p, 360, 600, 40, 170, 200, 255, 0f, 1000L, null) == null);
        });
        test("oneCapUsesRecentGapMemory", () -> {
            PixelDetector.GapMemory m = new PixelDetector.GapMemory(144f, 252f, 900L);
            PixelDetector.Result r = PixelDetector.detect(frame(true, true, false, 360, 600), 360, 600, 40, 170, 200, 255, 0f, 1000L, m);
            check("nonNull", r != null);
            if (r != null) check("single", r.usedSingleCap);
        });
        test("oneCapWithoutMemoryIsRejected", () ->
            check("null", PixelDetector.detect(frame(true, true, false, 360, 600), 360, 600, 40, 170, 200, 255, 0f, 1000L, null) == null));

        System.out.println("FlightControlPolicyTest");
        test("disabledAutopilotNeverTaps", () ->
            check("noTap", !new FlightControlPolicy().onDetection(200f, 100f, 1000L, 140L, 140L, false).tap));
        test("downwardThresholdTriggersOnlyOnceUntilRearmed", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            check("t1", p.onDetection(120f, 100f, 1000L, 100L, 100L, true).tap);
            check("t2", !p.onDetection(130f, 100f, 1050L, 100L, 100L, true).tap);
            check("t3", !p.onDetection(140f, 100f, 1100L, 100L, 100L, true).tap);
        });
        test("predictionUsesSmoothedVerticalVelocity", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            p.onDetection(100f, 300f, 1000L, 200L, 60L, true);
            FlightControlPolicy.Decision n = p.onDetection(120f, 110f, 1100L, 200L, 60L, true);
            check("pred>120", n.predictedY > 120f);
            check("vel>0", n.velocityY > 0f);
            check("tap", n.tap);
        });
        test("safetyCorridorBlocksTapOnlyWhenBirdIsAboveCorridor", () -> {
            FlightControlPolicy.Decision d = new FlightControlPolicy().onDetection(60f, 150f, 1000L, 60L, 60L, true, 80f, 220f);
            check("noTapAbove", !d.tap);
            check("reasonAbove", d.reason.contains("выше безопасной зоны"));
        });
        test("birdBelowCorridorIsLiftedNotIgnored", () -> {
            FlightControlPolicy.Decision d = new FlightControlPolicy().onDetection(230f, 150f, 1000L, 60L, 60L, true, 80f, 220f);
            check("tapBelow", d.tap);
        });
        test("consecutiveMissesWaitForDetectionWithoutDisarmingAutopilot", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            p.onDetection(100f, 200f, 1000L, 100L, 100L, true);
            for (int i = 0; i < 8; i++) {
                FlightControlPolicy.Decision miss = p.onMiss(1010L + i * 10, 100L, 100L);
                check("noTap" + i, !miss.tap);
                check("notDisarmed" + i, !miss.disarmed);
            }
            FlightControlPolicy.Decision recovered = p.onDetection(110f, 200f, 1200L, 100L, 100L, true);
            check("recovered", !recovered.disarmed && recovered.misses == 0);
        });
        test("cancelledGestureRearmsButStillHonorsCooldown", () -> {
            FlightControlPolicy p = new FlightControlPolicy(2L);
            check("t0", p.onDetection(120f, 100f, 1000L, 100L, 100L, true).tap);
            p.onGestureCancelled();
            check("cooldownBlocks", !p.onDetection(125f, 100f, 1050L, 100L, 100L, true).tap);
            check("afterCooldown", p.onDetection(135f, 100f, 1100L, 100L, 100L, true).tap);
        });
        test("rearmLatencyMultiplierIsConfigurable", () -> {
            FlightControlPolicy p = new FlightControlPolicy(3L);
            check("t0", p.onDetection(120f, 100f, 1000L, 100L, 100L, true).tap);
            p.onDetection(120f, 100f, 1100L, 100L, 100L, true);
            check("at200blocked", !p.onDetection(125f, 100f, 1200L, 100L, 100L, true).tap);
            check("at300tap", p.onDetection(130f, 100f, 1300L, 100L, 100L, true).tap);
        });
        test("frameGapResetsVelocityInsteadOfExtrapolatingStaleSample", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            p.onDetection(100f, 300f, 1000L, 100L, 100L, true);
            p.onDetection(110f, 300f, 1050L, 100L, 100L, true);
            FlightControlPolicy.Decision after = p.onDetection(200f, 300f, 1550L, 100L, 100L, true);
            check("velocityReset", Math.abs(after.velocityY) < 0.001f);
            check("predictedNoExtrapolation", Math.abs(after.predictedY - 200f) < 0.001f);
        });
        test("normalFrameIntervalKeepsVelocity", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            p.onDetection(100f, 300f, 1000L, 100L, 100L, true);
            FlightControlPolicy.Decision d = p.onDetection(110f, 300f, 1050L, 100L, 100L, true);
            check("velocityKept", d.velocityY > 0f);
        });
        test("upwardMotionRearmsAfterTap", () -> {
            FlightControlPolicy p = new FlightControlPolicy();
            check("t0", p.onDetection(150f, 100f, 1000L, 60L, 60L, true).tap);
            p.onDetection(120f, 100f, 1100L, 60L, 60L, true);
            check("noTapOnUp", !p.onDetection(90f, 100f, 1200L, 60L, 60L, true).tap);
            check("retapDown", p.onDetection(130f, 100f, 1400L, 60L, 60L, true).tap);
        });

        System.out.println("FrameTimestampMapperTest");
        test("convertsMonotonicTimestampIntoElapsedRealtimeDomain", () -> {
            FrameTimestampMapper.Mapped m = FrameTimestampMapper.map(9_900_000_000L, 20_100_000_000L, 10_000_000_000L);
            check("used", m.usedImageTimestamp);
            check("elapsed", m.elapsedRealtimeNanos == 20_000_000_000L);
            check("age100", m.ageMs == 100L);
        });
        test("fallsBackWhenClockDomainsCannotBeMappedPlausibly", () -> {
            long arrival = 20_100_000_000L;
            FrameTimestampMapper.Mapped m = FrameTimestampMapper.map(30_000_000_000L, arrival, 10_000_000_000L);
            check("notUsed", !m.usedImageTimestamp);
            check("arrival", m.elapsedRealtimeNanos == arrival);
            check("age0", m.ageMs == 0L);
        });
        test("missingImageTimestampUsesArrivalTime", () -> {
            FrameTimestampMapper.Mapped m = FrameTimestampMapper.map(0L, 123_000_000L, 100_000_000L);
            check("notUsed", !m.usedImageTimestamp);
            check("arrival", m.elapsedRealtimeNanos == 123_000_000L);
        });

        System.out.println("TOTAL passed=" + passed + " failed=" + failed);
    }
}
