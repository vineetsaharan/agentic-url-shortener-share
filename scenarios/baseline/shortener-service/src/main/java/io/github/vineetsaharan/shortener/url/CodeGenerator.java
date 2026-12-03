package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.common.ShortenerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigInteger;

/**
 * Produces unique 7-character codes: a database-backed counter, scrambled so consecutive links do not get
 * consecutive codes.
 *
 * <p>The scramble multiplies by a constant that is coprime with 62^7, which makes it a bijection on
 * [0, 62^7): different counter values can never produce the same code, so uniqueness needs no collision
 * handling. It hides the creation order from casual observers; it is not encryption, and codes must never be
 * treated as secrets. 62^7 is about 3.5 trillion, comfortably above the 1 billion target.
 */
@Component
public class CodeGenerator {

    static final int WIDTH = 7;
    static final BigInteger SPACE = BigInteger.valueOf(62).pow(WIDTH);
    static final BigInteger MULTIPLIER = BigInteger.valueOf(2_654_435_761L);

    private final IdBlockAllocator allocator;

    @Autowired
    public CodeGenerator(JdbcTemplate jdbc, ShortenerProperties properties) {
        this(new IdBlockAllocator(
                () -> jdbc.queryForObject("SELECT nextval('short_code_seq')", Long.class),
                properties.code().blockSize()));
    }

    CodeGenerator(IdBlockAllocator allocator) {
        this.allocator = allocator;
    }

    public String nextCode() {
        return encode(allocator.nextId());
    }

    static String encode(long id) {
        BigInteger value = BigInteger.valueOf(id);
        if (value.signum() < 0 || value.compareTo(SPACE) >= 0) {
            throw new IllegalStateException("Short-code space exhausted at id " + id);
        }
        return Base62.encode(value.multiply(MULTIPLIER).mod(SPACE).longValueExact(), WIDTH);
    }
}
