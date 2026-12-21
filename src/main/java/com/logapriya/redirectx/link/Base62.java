package com.logapriya.redirectx.link;

/**
 * Base62 (0-9, A-Z, a-z) encoding of non-negative longs. URL-safe without escaping.
 * 7 characters cover 62^7 ≈ 3.52 × 10^12 values (~41.7 bits).
 */
public final class Base62 {

    static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int BASE = 62;

    private Base62() {}

    public static String encode(long value) {
        if (value < 0) throw new IllegalArgumentException("value must be non-negative");
        if (value == 0) return "0";
        StringBuilder sb = new StringBuilder();
        while (value > 0) {
            sb.append(ALPHABET.charAt((int) (value % BASE)));
            value /= BASE;
        }
        return sb.reverse().toString();
    }

    /** Encodes and left-pads with '0' to exactly {@code length} characters. */
    public static String encode(long value, int length) {
        String s = encode(value);
        if (s.length() > length) throw new IllegalArgumentException("value does not fit in " + length + " chars");
        return "0".repeat(length - s.length()) + s;
    }

    public static long decode(String s) {
        if (s == null || s.isEmpty()) throw new IllegalArgumentException("empty input");
        long result = 0;
        for (int i = 0; i < s.length(); i++) {
            int digit = ALPHABET.indexOf(s.charAt(i));
            if (digit < 0) throw new IllegalArgumentException("invalid Base62 character: " + s.charAt(i));
            result = Math.addExact(Math.multiplyExact(result, BASE), digit);
        }
        return result;
    }

    /** 62^length, i.e. the size of the code space for a given length. */
    public static long space(int length) {
        long n = 1;
        for (int i = 0; i < length; i++) n = Math.multiplyExact(n, BASE);
        return n;
    }
}
