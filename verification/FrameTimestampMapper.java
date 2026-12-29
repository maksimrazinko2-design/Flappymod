/** Java port of FrameTimestampMapper.kt for verification only. */
public class FrameTimestampMapper {
    public static final class Mapped {
        public final long elapsedRealtimeNanos, ageMs, clockOffsetNanos; public final boolean usedImageTimestamp;
        Mapped(long e, long a, boolean u, long o) { elapsedRealtimeNanos = e; ageMs = a; usedImageTimestamp = u; clockOffsetNanos = o; }
    }
    public static Mapped map(long imageTimestampNanos, long arrivalElapsedRealtimeNanos, long arrivalMonotonicNanos) {
        return map(imageTimestampNanos, arrivalElapsedRealtimeNanos, arrivalMonotonicNanos, 1_000L, 50L);
    }
    public static Mapped map(long imageTimestampNanos, long arrivalElapsedRealtimeNanos, long arrivalMonotonicNanos, long maxAcceptedAgeMs, long maxFutureSkewMs) {
        long offset = arrivalElapsedRealtimeNanos - arrivalMonotonicNanos;
        if (imageTimestampNanos > 0L) {
            long mapped = imageTimestampNanos + offset;
            long ageNanos = arrivalElapsedRealtimeNanos - mapped;
            long minAge = -maxFutureSkewMs * 1_000_000L, maxAge = maxAcceptedAgeMs * 1_000_000L;
            if (ageNanos >= minAge && ageNanos <= maxAge) return new Mapped(mapped, Math.max(0L, ageNanos) / 1_000_000L, true, offset);
        }
        return new Mapped(arrivalElapsedRealtimeNanos, 0L, false, offset);
    }
}
