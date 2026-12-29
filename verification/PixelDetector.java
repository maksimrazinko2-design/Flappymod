import java.util.*;

/** Java port of PixelDetector.kt for verification only. */
public class PixelDetector {
    public static final float BIRD_X_END = 0.30f, BIRD_Y_START = 0.19f, BIRD_Y_END = 0.90f;
    public static final float PIPE_X_START = 0.30f, MIN_CAP_WIDTH = 0.13f, CAP_ASPECT = 2.2f;
    public static final float CAP_X_TOLERANCE = 0.055f, HAT_BASE_OFFSET = 0.017f;
    public static final long SINGLE_CAP_MEMORY_MS = 600L;

    public static final class Box {
        public final float left, top, right, bottom;
        public Box(float l, float t, float r, float b) { left = l; top = t; right = r; bottom = b; }
        public float width() { return right - left; }
        public float height() { return bottom - top; }
        public float centerY() { return (top + bottom) / 2f; }
    }
    public static final class GapMemory {
        public final float top, bottom; public final long atMs;
        public GapMemory(float t, float b, long a) { top = t; bottom = b; atMs = a; }
    }
    public static final class Result {
        public final float birdX, birdReferenceY, gapTop, gapBottom, targetY, confidence;
        public final Box birdBox, upperCap, lowerCap; public final boolean usedSingleCap;
        Result(float birdX, float birdReferenceY, float gapTop, float gapBottom, float targetY, float confidence,
               Box birdBox, Box upperCap, Box lowerCap, boolean usedSingleCap) {
            this.birdX = birdX; this.birdReferenceY = birdReferenceY; this.gapTop = gapTop; this.gapBottom = gapBottom;
            this.targetY = targetY; this.confidence = confidence; this.birdBox = birdBox; this.upperCap = upperCap;
            this.lowerCap = lowerCap; this.usedSingleCap = usedSingleCap;
        }
    }

    static final class Component {
        final int l, t, r, b, area;
        Component(int l, int t, int r, int b, int area) { this.l = l; this.t = t; this.r = r; this.b = b; this.area = area; }
        int width() { return r - l + 1; }
        int height() { return b - t + 1; }
        Box box(int scale) { return new Box(l * (float) scale, t * (float) scale, (r + 1) * (float) scale, (b + 1) * (float) scale); }
    }

    public static int samplingStep(int width) { return Math.max(1, (width + 359) / 360); }

    public static Result detect(int[] pixels, int width, int height, int capSMin, int capSMax, int capVMin, int capVMax,
                                float offsetFraction, long nowMs, GapMemory previousGap) {
        if (width < 240 || height < 400 || pixels.length < width * height) return null;
        int scale = samplingStep(width);
        int gw = (width + scale - 1) / scale, gh = (height + scale - 1) / scale;
        boolean[] red = new boolean[gw * gh], cyan = new boolean[gw * gh];
        int sMin = clamp(capSMin, 0, 255), sMax = clamp(capSMax, sMin, 255);
        int vMin = clamp(capVMin, 0, 255), vMax = clamp(capVMax, vMin, 255);
        int birdXEnd = (int) (width * BIRD_X_END), birdYStart = (int) (height * BIRD_Y_START), birdYEnd = (int) (height * BIRD_Y_END);
        int pipeXStart = (int) (width * PIPE_X_START);

        for (int gy = 0; gy < gh; gy++) {
            int y = Math.min(height - 1, gy * scale);
            for (int gx = 0; gx < gw; gx++) {
                int x = Math.min(width - 1, gx * scale);
                int argb = pixels[y * width + x];
                int r = (argb >>> 16) & 255, g = (argb >>> 8) & 255, b = argb & 255;
                int hi = Math.max(r, Math.max(g, b)), lo = Math.min(r, Math.min(g, b));
                int delta = hi - lo;
                int sat = hi == 0 ? 0 : delta * 255 / hi;
                int idx = gy * gw + gx;
                if (x < birdXEnd && y >= birdYStart && y <= birdYEnd && sat >= 140 && hi >= 120 && isRedHue(r, g, b, hi, delta)) red[idx] = true;
                if (x >= pipeXStart && sat >= sMin && sat <= sMax && hi >= vMin && hi <= vMax && isCyanHue(r, g, b, hi, delta)) cyan[idx] = true;
            }
        }

        List<Component> redComps = components(red, gw, gh);
        Component bird = null;
        for (Component c : redComps) if (bird == null || c.area > bird.area) bird = c;
        if (bird == null) return null;
        Box birdBox = bird.box(scale);
        float birdReferenceY = birdBox.bottom + height * HAT_BASE_OFFSET;

        List<Component> caps = new ArrayList<>();
        for (Component c : components(cyan, gw, gh)) {
            if (c.width() * (float) scale >= width * MIN_CAP_WIDTH && (float) c.width() > c.height() * CAP_ASPECT) caps.add(c);
        }
        caps.sort(Comparator.comparingInt(c -> c.l));
        if (caps.isEmpty()) return null;
        int nearestX = Integer.MAX_VALUE;
        for (Component c : caps) nearestX = Math.min(nearestX, c.l);
        List<Component> pair = new ArrayList<>();
        for (Component c : caps) if (Math.abs(c.l - nearestX) * (float) scale < width * CAP_X_TOLERANCE) pair.add(c);
        pair.sort(Comparator.comparingInt(c -> c.t));
        if (pair.size() > 2) pair = new ArrayList<>(pair.subList(0, 2));

        Box upper, lower; boolean single = false;
        if (pair.size() >= 2) {
            upper = pair.get(0).box(scale); lower = pair.get(1).box(scale);
        } else {
            if (previousGap == null) return null;
            long age = nowMs - previousGap.atMs;
            if (age < 0 || age > SINGLE_CAP_MEMORY_MS) return null;
            Box cap = (pair.isEmpty() ? caps.get(0) : pair.get(0)).box(scale);
            float oldHeight = previousGap.bottom - previousGap.top;
            if (cap.centerY() <= (previousGap.top + previousGap.bottom) / 2f) {
                upper = cap;
                float lowerTop = cap.bottom + oldHeight;
                lower = new Box(cap.left, lowerTop, cap.right, lowerTop + Math.max(1f, cap.height()));
            } else {
                lower = cap;
                float upperBottom = cap.top - oldHeight;
                upper = new Box(cap.left, upperBottom - Math.max(1f, cap.height()), cap.right, upperBottom);
            }
            single = true;
        }
        float gapTop = upper.bottom, gapBottom = lower.top;
        if (gapBottom <= gapTop) return null;
        float target = (gapTop + gapBottom) / 2f + offsetFraction * height;
        float areaSum = 0f;
        for (Component c : pair) areaSum += c.area;
        float conf = Math.min(0.99f, 0.65f + Math.min(0.25f, bird.area / 120f) + Math.min(0.10f, areaSum / 400f));
        if (single) conf -= 0.12f;
        return new Result(birdBox.right, birdReferenceY, gapTop, gapBottom, target, conf, birdBox, upper, lower, single);
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    static float degrees(int r, int g, int b, int hi, int d) {
        float hue6 = (hi == r) ? (float) (g - b) / d : (hi == g) ? 2f + (float) (b - r) / d : 4f + (float) (r - g) / d;
        float deg = hue6 * 60f;
        return ((deg % 360f) + 360f) % 360f;
    }
    static boolean isRedHue(int r, int g, int b, int hi, int d) {
        if (d == 0) return false;
        float deg = degrees(r, g, b, hi, d);
        return deg <= 20f || deg >= 336f;
    }
    static boolean isCyanHue(int r, int g, int b, int hi, int d) {
        if (d == 0) return false;
        float deg = degrees(r, g, b, hi, d);
        return deg >= 172f && deg <= 208f;
    }

    static List<Component> components(boolean[] mask, int width, int height) {
        boolean[] seen = new boolean[mask.length];
        int[] queue = new int[mask.length];
        List<Component> out = new ArrayList<>();
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start] || seen[start]) continue;
            int head = 0, tail = 0;
            queue[tail++] = start; seen[start] = true;
            int l = width, t = height, r = 0, b = 0, area = 0;
            while (head < tail) {
                int i = queue[head++]; int x = i % width, y = i / width;
                l = Math.min(l, x); t = Math.min(t, y); r = Math.max(r, x); b = Math.max(b, y); area++;
                for (int ny = Math.max(0, y - 1); ny <= Math.min(height - 1, y + 1); ny++)
                    for (int nx = Math.max(0, x - 1); nx <= Math.min(width - 1, x + 1); nx++) {
                        int ni = ny * width + nx;
                        if (mask[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni; }
                    }
            }
            if (area >= 2) out.add(new Component(l, t, r, b, area));
        }
        return out;
    }
}
