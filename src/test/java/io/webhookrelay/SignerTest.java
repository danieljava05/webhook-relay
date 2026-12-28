package io.webhookrelay;

import static org.assertj.core.api.Assertions.assertThat;

import io.webhookrelay.signing.Signer;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SignerTest {

    private static final String SECRET = "whsec_test";
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    @Test
    void aFreshSignatureVerifies() {
        Instant now = Instant.now();
        String header = Signer.sign(SECRET, now.getEpochSecond(), "{\"a\":1}");
        assertThat(Signer.verify(SECRET, header, "{\"a\":1}", TOLERANCE, now)).isTrue();
    }

    @Test
    void aTamperedBodyFails() {
        Instant now = Instant.now();
        String header = Signer.sign(SECRET, now.getEpochSecond(), "{\"amount\":100}");
        assertThat(Signer.verify(SECRET, header, "{\"amount\":999}", TOLERANCE, now)).isFalse();
    }

    @Test
    void aWrongSecretFails() {
        Instant now = Instant.now();
        String header = Signer.sign(SECRET, now.getEpochSecond(), "x");
        assertThat(Signer.verify("whsec_other", header, "x", TOLERANCE, now)).isFalse();
    }

    @Test
    void anOldTimestampIsRejectedEvenWithAValidSignature() {
        Instant now = Instant.now();
        long old = now.minusSeconds(3600).getEpochSecond();
        String header = Signer.sign(SECRET, old, "x");
        assertThat(Signer.verify(SECRET, header, "x", TOLERANCE, now)).isFalse();
    }

    @Test
    void aChangedTimestampBreaksTheSignature() {
        Instant now = Instant.now();
        String header = Signer.sign(SECRET, now.getEpochSecond(), "x");
        String forged = header.replace("t=" + now.getEpochSecond(), "t=" + (now.getEpochSecond() + 1));
        assertThat(Signer.verify(SECRET, forged, "x", TOLERANCE, now)).isFalse();
    }

    @Test
    void malformedHeadersFailWithoutThrowing() {
        Instant now = Instant.now();
        assertThat(Signer.verify(SECRET, null, "x", TOLERANCE, now)).isFalse();
        assertThat(Signer.verify(SECRET, "", "x", TOLERANCE, now)).isFalse();
        assertThat(Signer.verify(SECRET, "t=abc,v1=00", "x", TOLERANCE, now)).isFalse();
        assertThat(Signer.verify(SECRET, "v1=00", "x", TOLERANCE, now)).isFalse();
    }
}
