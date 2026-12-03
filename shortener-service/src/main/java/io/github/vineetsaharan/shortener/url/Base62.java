package io.github.vineetsaharan.shortener.url;

/** Fixed-width base62 encoding, so every generated code has the same length. */
final class Base62 {

    private static final char[] ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();

    private Base62() {
    }

    static String encode(long value, int width) {
        if (value < 0) {
            throw new IllegalArgumentException("Negative value");
        }
        char[] out = new char[width];
        long remaining = value;
        for (int i = width - 1; i >= 0; i--) {
            out[i] = ALPHABET[(int) (remaining % 62)];
            remaining /= 62;
        }
        if (remaining != 0) {
            throw new IllegalArgumentException("Value does not fit in " + width + " base62 characters");
        }
        return new String(out);
    }
}
