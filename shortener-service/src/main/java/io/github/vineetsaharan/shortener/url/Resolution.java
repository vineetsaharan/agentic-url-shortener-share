package io.github.vineetsaharan.shortener.url;

/** Outcome of looking up a short code on the redirect path. {@code longUrl} is set only when FOUND. */
public record Resolution(Status status, String longUrl) {

    public enum Status { FOUND, NOT_FOUND, EXPIRED }

    static final Resolution NOT_FOUND = new Resolution(Status.NOT_FOUND, null);
    static final Resolution EXPIRED = new Resolution(Status.EXPIRED, null);

    static Resolution found(String longUrl) {
        return new Resolution(Status.FOUND, longUrl);
    }
}
