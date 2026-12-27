package com.hnp.filemanagement.identity.otp;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/** How sending the codes has gone since the start: the failures in a row, for {@code OtpCheck} to tell people of. */
@Component
public class OtpHealth {

    private final AtomicInteger failuresInARow = new AtomicInteger();

    OtpSender.Outcome record(OtpSender.Outcome outcome) {
        if (outcome.sent()) {
            failuresInARow.set(0);
        } else {
            failuresInARow.incrementAndGet();
        }
        return outcome;
    }

    public int failuresInARow() {
        return failuresInARow.get();
    }
}
