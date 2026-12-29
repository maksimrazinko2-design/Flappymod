/** Java port of FlightControlPolicy.kt (rb2 version) for verification only. */
public class FlightControlPolicy {
    static final long MAX_VELOCITY_GAP_MS = 200L;
    public static final class Decision {
        public final boolean tap; public final Float predictedY; public final float velocityY;
        public final int misses; public final boolean disarmed; public final String reason;
        Decision(boolean tap, Float predictedY, float velocityY, int misses, boolean disarmed, String reason) {
            this.tap = tap; this.predictedY = predictedY; this.velocityY = velocityY; this.misses = misses; this.disarmed = disarmed; this.reason = reason;
        }
    }
    private final int missLimit; private final long maxExtrapolationMs; private final float hysteresisPx; private final float upwardVelocityPxPerSec; private final long rearmLatencyMultiplier;
    private float previousY = Float.NaN; private long previousAtMs = 0L; private float velocityY = 0f;
    private long lastTapAtMs = Long.MIN_VALUE / 2; private boolean armed = true; private int misses = 0;
    private float lastBirdY = Float.NaN, lastTargetY = Float.NaN; private long lastDetectionAtMs = 0L;
    private boolean disarmed = false; private float safeTop = Float.NEGATIVE_INFINITY, safeBottom = Float.POSITIVE_INFINITY;

    public FlightControlPolicy() { this(4, 120L, 8f, 35f, 2L); }
    public FlightControlPolicy(int missLimit, long maxExtrapolationMs, float hysteresisPx, float upwardVelocityPxPerSec, long rearmLatencyMultiplier) {
        this.missLimit = missLimit; this.maxExtrapolationMs = maxExtrapolationMs; this.hysteresisPx = hysteresisPx;
        this.upwardVelocityPxPerSec = upwardVelocityPxPerSec; this.rearmLatencyMultiplier = rearmLatencyMultiplier;
    }
    public FlightControlPolicy(long rearmLatencyMultiplier) { this(4, 120L, 8f, 35f, rearmLatencyMultiplier); }

    public boolean isDisarmed() { return disarmed; }
    public void reset() {
        previousY = Float.NaN; previousAtMs = 0L; velocityY = 0f; lastTapAtMs = Long.MIN_VALUE / 2; armed = true; misses = 0;
        lastBirdY = Float.NaN; lastTargetY = Float.NaN; lastDetectionAtMs = 0L; disarmed = false;
        safeTop = Float.NEGATIVE_INFINITY; safeBottom = Float.POSITIVE_INFINITY;
    }
    public Decision onMiss(long nowMs, long pipelineLatencyMs, long cooldownMs) {
        misses++;
        if (misses >= missLimit) { disarmed = true; return new Decision(false, null, velocityY, misses, true, "Потеря детекции: " + misses + " промаха подряд"); }
        long age = nowMs - lastDetectionAtMs;
        if (Float.isFinite(lastBirdY) && age >= 0 && age <= maxExtrapolationMs) {
            float predicted = lastBirdY + velocityY * (age / 1000f + Math.max(0L, pipelineLatencyMs) / 1000f);
            return evaluate(predicted, lastTargetY, nowMs, pipelineLatencyMs, cooldownMs, "Экстраполяция после промаха " + misses + "/" + missLimit);
        }
        return new Decision(false, null, velocityY, misses, false, "Нет детекции · ожидание");
    }
    public Decision onDetection(float birdY, float targetY, long timestampMs, long pipelineLatencyMs, long cooldownMs, boolean enabled, float safeTopY, float safeBottomY) {
        if (disarmed) return new Decision(false, null, velocityY, misses, true, "Автопилот заблокирован после потери детекции");
        if (!enabled) return new Decision(false, birdY, velocityY, misses, false, "Автопилот выключен");
        misses = 0;
        long gapMs = timestampMs - previousAtMs;
        if (Float.isFinite(previousY) && gapMs > MAX_VELOCITY_GAP_MS) {
            velocityY = 0f;
        } else if (Float.isFinite(previousY) && gapMs > 0L) {
            float dt = Math.max(8L, gapMs) / 1000f;
            float instant = (birdY - previousY) / dt;
            velocityY = velocityY * 0.65f + instant * 0.35f;
        }
        previousY = birdY; previousAtMs = timestampMs;
        lastBirdY = birdY; lastTargetY = targetY; lastDetectionAtMs = timestampMs;
        safeTop = safeTopY; safeBottom = safeBottomY;
        long latency = Math.max(60L, Math.min(2000L, pipelineLatencyMs));
        float predicted = birdY + velocityY * (latency / 1000f);
        return evaluate(predicted, targetY, timestampMs, latency, cooldownMs, "Сопровождение");
    }
    public Decision onDetection(float birdY, float targetY, long ts, long lat, long cd, boolean enabled) {
        return onDetection(birdY, targetY, ts, lat, cd, enabled, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
    }
    public synchronized void onGestureCancelled() { if (!disarmed) armed = true; }

    private Decision evaluate(float predictedY, float targetY, long nowMs, long latencyMs, long cooldownMs, String base) {
        long effectiveCooldown = Math.max(Math.max(60L, cooldownMs), latencyMs);
        long elapsed = nowMs - lastTapAtMs;
        if (!armed && ((velocityY < -upwardVelocityPxPerSec && predictedY < targetY - hysteresisPx)
                || elapsed >= Math.max(effectiveCooldown, latencyMs * Math.max(1L, rearmLatencyMultiplier)))) {
            armed = true;
        }
        // Block taps only when the bird is ABOVE the safe corridor (lifting would push it out of the gap).
        // Below the corridor a tap is required; blocking it there is what killed the bird in simulation.
        boolean tooHigh = predictedY < safeTop;
        boolean shouldTap = armed && !tooHigh && predictedY > targetY + hysteresisPx && elapsed >= effectiveCooldown;
        if (shouldTap) {
            armed = false; lastTapAtMs = nowMs;
            return new Decision(true, predictedY, velocityY, misses, false, "Касание · прогноз=" + (int) predictedY + " цель=" + (int) targetY);
        }
        String reason = tooHigh ? "Птица выше безопасной зоны проёма" : !armed ? "Повторное касание заблокировано" : base;
        return new Decision(false, predictedY, velocityY, misses, false, reason);
    }
}
