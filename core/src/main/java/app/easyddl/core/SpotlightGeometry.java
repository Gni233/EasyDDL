package app.easyddl.core;

/**
 * Shared geometry for the first-use spotlight: one highlighted target, a dimmed outer layer and a
 * hint card that must stay inside the safe area and away from the target.
 *
 * <p>Platforms pass their own logical pixels: Windows uses Swing points, Android passes dp-pixels
 * after converting the real view bounds. Keeping the arithmetic here makes both surfaces agree on
 * the 8–12px halo, the 10px radius and the "never cover the target" rule.
 */
public final class SpotlightGeometry {
    public static final int RADIUS = 10;
    public static final int PADDING_MIN = 6;
    public static final int PADDING_MAX = 10;
    public static final int GAP = 12;

    public record Rect(int x, int y, int width, int height) {
        public Rect {
            width = Math.max(0, width);
            height = Math.max(0, height);
        }

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public int centerX() {
            return x + width / 2;
        }

        public int centerY() {
            return y + height / 2;
        }

        public boolean contains(int px, int py) {
            return px >= x && px < right() && py >= y && py < bottom();
        }

        public boolean intersects(Rect other) {
            return other != null && x < other.right() && other.x < right()
                    && y < other.bottom() && other.y < bottom();
        }

        public Rect inflate(int amount) {
            return new Rect(x - amount, y - amount, width + amount * 2, height + amount * 2);
        }

        public Rect clamp(Rect bounds) {
            int w = Math.min(width, bounds.width);
            int h = Math.min(height, bounds.height);
            int left = bounds.x;
            int top = bounds.y;
            int maxX = bounds.right() - w;
            int maxY = bounds.bottom() - h;
            return new Rect(Math.max(left, Math.min(x, maxX)), Math.max(top, Math.min(y, maxY)), w, h);
        }
    }

    public record Layout(Rect hole, Rect card, boolean above) {}

    /** Halo padding grows with the target but never leaves the requested 8–12 logical pixels. */
    public static int padding(Rect target) {
        int longest = Math.max(target.width(), target.height());
        return Math.max(PADDING_MIN, Math.min(PADDING_MAX, Math.round(longest * 0.06f)));
    }

    public static Rect hole(Rect target, int width, int height) {
        return target.inflate(padding(target)).clamp(new Rect(0, 0, width, height));
    }

    /** Smoothly moves/resizes the spotlight between two real targets for step transitions. */
    public static Rect lerp(Rect from, Rect to, double t) {
        if (from == null) return to;
        if (to == null) return from;
        double clamped = Math.max(0, Math.min(1, t));
        return new Rect(
                (int) Math.round(from.x() + (to.x() - from.x()) * clamped),
                (int) Math.round(from.y() + (to.y() - from.y()) * clamped),
                (int) Math.round(from.width() + (to.width() - from.width()) * clamped),
                (int) Math.round(from.height() + (to.height() - from.height()) * clamped));
    }

    /**
     * Places the hint card where it cannot cover the lit target: above or below first, then the
     * left/right side, and finally a docked top/bottom band. Candidates are only accepted when
     * the whole card fits inside the safe area and does not intersect the hole, so a 320dp phone
     * or a large font never puts the card over the target's label. If the surface is physically
     * smaller than hole + card, the candidate with the smallest overlap is returned (still
     * on-screen); callers can then scroll the target to leave room.
     */
    public static Layout place(Rect target, int width, int height, Rect safe, int cardWidth, int cardHeight) {
        Rect bounds = new Rect(0, 0, width, height);
        Rect normalizedSafe = (safe == null ? bounds : safe).clamp(bounds);
        Rect targetRect = target.clamp(bounds);
        Rect hole = hole(targetRect, width, height);

        int cardW = Math.max(0, Math.min(cardWidth, normalizedSafe.width()));
        int cardH = Math.max(0, Math.min(cardHeight, normalizedSafe.height()));
        int centeredX = clamp(hole.centerX() - cardW / 2, normalizedSafe.x(), normalizedSafe.right() - cardW);
        int centeredY = clamp(hole.centerY() - cardH / 2, normalizedSafe.y(), normalizedSafe.bottom() - cardH);

        var candidates = new java.util.ArrayList<Candidate>();
        // Preferred: directly above then below, horizontally centred on the target.
        candidates.add(new Candidate(new Rect(centeredX, hole.y() - GAP - cardH, cardW, cardH), true));
        candidates.add(new Candidate(new Rect(centeredX, hole.bottom() + GAP, cardW, cardH), false));
        // Then the sides, which also keep the label readable on tall/narrow screens.
        candidates.add(new Candidate(new Rect(hole.x() - GAP - cardW, centeredY, cardW, cardH), false));
        candidates.add(new Candidate(new Rect(hole.right() + GAP, centeredY, cardW, cardH), false));
        // Last resort: docked bands; callers scroll the target out of the chosen band.
        candidates.add(new Candidate(new Rect(centeredX, normalizedSafe.bottom() - cardH, cardW, cardH), false));
        candidates.add(new Candidate(new Rect(centeredX, normalizedSafe.y(), cardW, cardH), false));

        Candidate best = null;
        long bestOverlap = Long.MAX_VALUE;
        for (Candidate candidate : candidates) {
            Rect card = candidate.rect.clamp(normalizedSafe);
            if (card.width() != cardW || card.height() != cardH) continue;
            long overlap = overlapArea(card, hole);
            if (overlap == 0) return new Layout(hole, card, candidate.above);
            if (overlap < bestOverlap) {
                bestOverlap = overlap;
                best = candidate;
            }
        }
        Rect card = (best == null ? new Rect(centeredX, centeredY, cardW, cardH) : best.rect).clamp(normalizedSafe);
        return new Layout(hole, card, best != null && best.above);
    }

    private record Candidate(Rect rect, boolean above) {}

    private static int clamp(int value, int minimum, int maximum) {
        if (maximum < minimum) return minimum;
        return Math.max(minimum, Math.min(value, maximum));
    }

    private static long overlapArea(Rect first, Rect second) {
        int width = Math.min(first.right(), second.right()) - Math.max(first.x(), second.x());
        int height = Math.min(first.bottom(), second.bottom()) - Math.max(first.y(), second.y());
        return width <= 0 || height <= 0 ? 0 : (long) width * height;
    }

    private SpotlightGeometry() {}
}
