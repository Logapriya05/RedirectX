package com.logapriya.redirectx.link;

/** Produces candidate short codes. Candidates may collide; the database unique constraint decides. */
public interface ShortCodeGenerator {
    String next();
}
