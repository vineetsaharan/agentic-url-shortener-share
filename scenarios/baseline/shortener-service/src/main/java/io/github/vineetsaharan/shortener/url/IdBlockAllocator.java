package io.github.vineetsaharan.shortener.url;

import java.util.function.LongSupplier;

/**
 * Hands out unique ids from blocks reserved in advance, so creating a link needs a database round trip for the
 * sequence only once per block instead of once per link.
 *
 * <p>The sequence must advance by exactly {@code blockSize} per call. That coupling is easy to break by editing one
 * side only, so the first use calls the sequence twice and fails fast if the step is not {@code blockSize}.
 * Ids left unused in a block when an instance stops are simply skipped; uniqueness is what matters, not density.
 */
public class IdBlockAllocator {

    private final LongSupplier sequence;
    private final int blockSize;
    private boolean verified;
    private long next;
    private long blockEnd;

    public IdBlockAllocator(LongSupplier sequence, int blockSize) {
        if (blockSize < 1) {
            throw new IllegalArgumentException("blockSize must be at least 1");
        }
        this.sequence = sequence;
        this.blockSize = blockSize;
    }

    public synchronized long nextId() {
        if (next >= blockEnd) {
            long start = reserveBlock();
            next = start;
            blockEnd = start + blockSize;
        }
        return next++;
    }

    private long reserveBlock() {
        if (!verified) {
            long first = sequence.getAsLong();
            long second = sequence.getAsLong();
            if (second - first != blockSize) {
                throw new IllegalStateException("Sequence step is " + (second - first) + " but shortener.code.block-size is "
                        + blockSize + "; they must match or ids would repeat");
            }
            verified = true;
            return second;
        }
        return sequence.getAsLong();
    }
}
