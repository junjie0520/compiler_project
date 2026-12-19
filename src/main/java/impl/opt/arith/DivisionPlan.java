package impl.opt.arith;

/** Signed reciprocal for a non-power-of-two constant divisor. */
public record DivisionPlan(long magnitude, int signedShift, long signedMultiplier) {
    public static DivisionPlan forDivisor(int divisor) {
        long magnitude = Math.abs((long) divisor);
        if ((magnitude & (magnitude - 1)) == 0) {
            throw new IllegalArgumentException("expected a nonzero, non-power-of-two divisor");
        }
        int shift = chooseShift(magnitude);
        long multiplier = ((1L << shift) + magnitude - 1) / magnitude;
        return new DivisionPlan(magnitude, shift, multiplier);
    }

    private static int chooseShift(long magnitude) {
        int limit = 31 + Long.SIZE - Long.numberOfLeadingZeros(magnitude);
        for (int shift = 32; shift < limit; shift++) {
            long scale = 1L << shift;
            long error = ((scale + magnitude - 1) / magnitude) * magnitude - scale;
            // Even at |x| = 2^31, rounding up must add less than one unit of the division remainder.
            if (error < (1L << (shift - 31))) return shift;
        }
        return limit;
    }
}
