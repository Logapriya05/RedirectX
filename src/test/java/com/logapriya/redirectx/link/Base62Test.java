package com.logapriya.redirectx.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;

import org.junit.jupiter.api.Test;

class Base62Test {

    @Test
    void roundTripsKnownAndRandomValues() {
        assertThat(Base62.encode(0)).isEqualTo("0");
        assertThat(Base62.encode(61)).isEqualTo("z");
        assertThat(Base62.encode(62)).isEqualTo("10");
        assertThat(Base62.decode("zzzzzzz")).isEqualTo(Base62.space(7) - 1);
        Random r = new Random(42);
        for (int i = 0; i < 10_000; i++) {
            long v = r.nextLong(Long.MAX_VALUE);
            assertThat(Base62.decode(Base62.encode(v))).isEqualTo(v);
        }
    }

    @Test
    void padsToFixedLength() {
        assertThat(Base62.encode(5, 7)).isEqualTo("0000005");
        assertThat(Base62.decode("0000005")).isEqualTo(5);
        assertThatThrownBy(() -> Base62.encode(Base62.space(7), 7)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> Base62.encode(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Base62.decode("ab-c")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Base62.decode("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Base62.decode("zzzzzzzzzzzzzzz")).isInstanceOf(ArithmeticException.class);
    }
}
