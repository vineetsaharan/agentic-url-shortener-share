package io.github.vineetsaharan.shortener.url;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodeGenerationTest {

    /** A sequence that advances by 100 per call, like short_code_seq. */
    private static IdBlockAllocator allocator(int blockSize, AtomicLong calls) {
        AtomicLong next = new AtomicLong(1);
        return new IdBlockAllocator(() -> {
            calls.incrementAndGet();
            return next.getAndAdd(blockSize);
        }, blockSize);
    }

    @Test
    void base62EncodesToAFixedWidthAndRejectsOverflow() {
        assertThat(Base62.encode(0, 7)).isEqualTo("0000000");
        assertThat(Base62.encode(61, 3)).isEqualTo("00z");
        assertThat(Base62.encode(62, 3)).isEqualTo("010");
        assertThatThrownBy(() -> Base62.encode(62L * 62L * 62L, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Base62.encode(-1, 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theScrambleMultiplierIsCoprimeWithTheCodeSpaceSoItIsABijection() {
        assertThat(CodeGenerator.MULTIPLIER.gcd(CodeGenerator.SPACE)).isEqualTo(BigInteger.ONE);
    }

    @Test
    void codesAreSevenCharactersFromTheAlphabet() {
        for (long id = 1; id <= 1000; id++) {
            assertThat(CodeGenerator.encode(id)).hasSize(7).matches("[0-9A-Za-z]{7}");
        }
    }

    @Test
    void aMillionConsecutiveIdsProduceAMillionDistinctCodes() {
        Set<String> codes = new HashSet<>();
        for (long id = 1; id <= 1_000_000; id++) {
            assertThat(codes.add(CodeGenerator.encode(id))).as("id %d collided", id).isTrue();
        }
    }

    @Test
    void idsFarApartStayDistinctToo() {
        Set<String> codes = new HashSet<>();
        long step = 3_521_614_606_208L / 100_000;
        for (int i = 0; i < 100_000; i++) {
            assertThat(codes.add(CodeGenerator.encode(1 + i * step))).isTrue();
        }
    }

    @Test
    void consecutiveIdsDoNotGiveConsecutiveOrObviouslyRelatedCodes() {
        List<String> first = List.of(CodeGenerator.encode(1), CodeGenerator.encode(2), CodeGenerator.encode(3));

        assertThat(first).doesNotHaveDuplicates();
        assertThat(first.get(0).substring(0, 4)).isNotEqualTo(first.get(1).substring(0, 4));
        assertThat(first.get(1).substring(0, 4)).isNotEqualTo(first.get(2).substring(0, 4));
    }

    @Test
    void theCodeSpaceIsFarLargerThanTheBillionLinkTarget() {
        assertThat(CodeGenerator.SPACE).isGreaterThan(BigInteger.valueOf(1_000_000_000L).multiply(BigInteger.valueOf(1000)));
        assertThatThrownBy(() -> CodeGenerator.encode(CodeGenerator.SPACE.longValueExact()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("exhausted");
    }

    @Test
    void blocksAreReservedOnceAndHandedOutOneIdAtATime() {
        AtomicLong calls = new AtomicLong();
        IdBlockAllocator allocator = allocator(100, calls);

        for (int i = 0; i < 250; i++) {
            allocator.nextId();
        }

        // Two calls verify the step on first use (the first block is discarded). Blocks 101-200, 201-300 and
        // 301-400 then cover the 250 ids, which accounts for the last two calls.
        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void idsAreUniqueAndIncreasingWithinAnInstance() {
        IdBlockAllocator allocator = allocator(100, new AtomicLong());
        long previous = 0;
        for (int i = 0; i < 1000; i++) {
            long id = allocator.nextId();
            assertThat(id).isGreaterThan(previous);
            previous = id;
        }
    }

    @Test
    void aSequenceStepThatDoesNotMatchTheBlockSizeFailsFastInsteadOfRepeatingIds() {
        AtomicLong next = new AtomicLong(1);
        IdBlockAllocator mismatched = new IdBlockAllocator(() -> next.getAndAdd(1), 100);

        assertThatThrownBy(mismatched::nextId)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("must match");
    }

    @Test
    void twoInstancesSharingOneSequenceNeverHandOutTheSameId() {
        AtomicLong shared = new AtomicLong(1);
        IdBlockAllocator a = new IdBlockAllocator(() -> shared.getAndAdd(100), 100);
        IdBlockAllocator b = new IdBlockAllocator(() -> shared.getAndAdd(100), 100);
        Set<Long> seen = new HashSet<>();

        for (int i = 0; i < 1000; i++) {
            assertThat(seen.add(a.nextId())).isTrue();
            assertThat(seen.add(b.nextId())).isTrue();
        }
    }

    @Test
    void concurrentCallersGetDistinctIds() throws Exception {
        IdBlockAllocator allocator = allocator(100, new AtomicLong());
        Set<Long> ids = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int t = 0; t < 8; t++) {
            pool.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    ids.add(allocator.nextId());
                }
            });
        }
        pool.shutdown();

        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        assertThat(ids).hasSize(16_000);
    }
}
