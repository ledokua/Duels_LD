package net.ledok.duels_ld.tournament;

/**
 * An arena's box for tournament spectators (1.17.0): block corners pos1/pos2, max side +1 like the arena code.
 * The leash, the camera check and the viewing spot. Pure, unit tested.
 */
public record SpectateBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    /** How far outside the box a spectator may drift before being pulled back (blocks). */
    public static final double LEASH_MARGIN = 2.0;

    public static SpectateBounds of(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new SpectateBounds(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, Math.max(z1, z2) + 1);
    }

    /** Inside the box grown by {@code margin} on every side. */
    public boolean contains(double x, double y, double z, double margin) {
        return x >= minX - margin && x <= maxX + margin && y >= minY - margin && y <= maxY + margin
                && z >= minZ - margin && z <= maxZ + margin;
    }

    /** The nearest point inside the box, kept {@code inset} away from its walls (or its middle when too thin). */
    public double[] clamp(double x, double y, double z, double inset) {
        return new double[]{clampAxis(x, minX, maxX, inset), clampAxis(y, minY, maxY, inset), clampAxis(z, minZ, maxZ, inset)};
    }

    private static double clampAxis(double v, double min, double max, double inset) {
        if (max - min <= 2 * inset) return (min + max) / 2;
        return Math.max(min + inset, Math.min(max - inset, v));
    }

    /**
     * Where a spectator arrives: above the middle of the box, 6 blocks over the fighters' spawn height (NaN = no
     * spawn known: halfway up), kept inside the box.
     */
    public double[] viewPoint(double spawnY) {
        double y = Double.isNaN(spawnY) ? (minY + maxY) / 2 : spawnY + 6;
        return clamp((minX + maxX) / 2, y, (minZ + maxZ) / 2, 1.0);
    }
}
