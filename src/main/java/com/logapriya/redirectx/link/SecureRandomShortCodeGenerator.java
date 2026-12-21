package com.logapriya.redirectx.link;

import java.security.SecureRandom;

import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;

/**
 * Uniform random value in [0, 62^length) from a CSPRNG, Base62-encoded and zero-padded.
 * Unpredictable (codes cannot be enumerated like sequential ids), but can collide: see LinkService.
 */
@Component
public class SecureRandomShortCodeGenerator implements ShortCodeGenerator {

    private final SecureRandom random = new SecureRandom();
    private final int length;
    private final long space;

    public SecureRandomShortCodeGenerator(AppProperties props) {
        this.length = props.shortcode().length();
        this.space = Base62.space(length);
    }

    @Override
    public String next() {
        return Base62.encode(random.nextLong(space), length);
    }
}
