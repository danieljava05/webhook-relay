package io.webhookrelay;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.webhookrelay.endpoint.InvalidTargetException;
import io.webhookrelay.endpoint.TargetValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TargetValidatorTest {

    private final TargetValidator strict = new TargetValidator(false);

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1/hook",
            "http://localhost/hook",
            "http://10.0.0.5/hook",
            "http://192.168.1.10/hook",
            "http://172.16.0.1/hook",
            "http://169.254.169.254/latest/meta-data",
            "http://0.0.0.0/hook",
            "http://100.64.0.1/hook",
            "http://[::1]/hook",
            "http://[fd00::1]/hook"})
    void internalAddressesAreRefused(String url) {
        assertThatThrownBy(() -> strict.validate(url)).isInstanceOf(InvalidTargetException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://example.com/x", "file:///etc/passwd", "not a url", "http:///nohost", "http://user:pass@8.8.8.8/x"})
    void badSchemesAndShapesAreRefused(String url) {
        assertThatThrownBy(() -> strict.validate(url)).isInstanceOf(InvalidTargetException.class);
    }

    @Test
    void aPublicAddressIsAccepted() {
        assertThatCode(() -> strict.validate("https://8.8.8.8/hook")).doesNotThrowAnyException();
    }

    @Test
    void privateAddressesAreAllowedOnlyWhenExplicitlyEnabled() {
        assertThatCode(() -> new TargetValidator(true).validate("http://127.0.0.1:9000/hook")).doesNotThrowAnyException();
    }
}
