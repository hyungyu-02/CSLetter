package dev.csletter.scheduler;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.csletter.email.*;
import dev.csletter.generation.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import org.springframework.mock.env.MockEnvironment;

class SchedulerConfigTest {
    LlmProvider llm = mock(LlmProvider.class);
    LetterMailProvider mail = mock(LetterMailProvider.class);

    SchedulerProperties flags(boolean gen, boolean send, boolean recovery) {
        return new SchedulerProperties(
                new SchedulerProperties.Switch(gen),
                new SchedulerProperties.Switch(send),
                new SchedulerProperties.Recovery(recovery, 30000));
    }

    MockEnvironment env(String profile) {
        var e = new MockEnvironment();
        e.setActiveProfiles(profile);
        return e;
    }

    @BeforeEach
    void reset() {
        when(llm.name()).thenReturn("disabled");
        when(mail.name()).thenReturn("disabled");
    }

    @Test
    void safeDefaultsAreDisabled() {
        var p = new SchedulerProperties(null, null, null);
        assertThat(p.generation().enabled()).isFalse();
        assertThat(p.delivery().enabled()).isFalse();
        assertThat(p.recovery().enabled()).isFalse();
        assertThat(p.recovery().intervalMillis()).isEqualTo(30000);
        SchedulerConfig.validate(p, llm, mail, env("prod"));
    }

    @ParameterizedTest
    @CsvSource({"true,false,false", "false,true,false", "false,false,true"})
    void enabledRoleRequiresProvider(boolean g, boolean d, boolean r) {
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(g, d, r), llm, mail, env("prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void localAllowsOnlyFakeAndMailpit() {
        when(llm.name()).thenReturn("fake");
        when(mail.name()).thenReturn("mailpit");
        SchedulerConfig.validate(flags(true, true, true), llm, mail, env("local"));
        when(mail.name()).thenReturn("resend");
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(true, true, true), llm, mail, env("local")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void productionRejectsFakeProviders() {
        when(llm.name()).thenReturn("fake");
        when(mail.name()).thenReturn("mailpit");
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(true, true, true), llm, mail, env("prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void productionRequiresRealAdapterType() {
        when(llm.name()).thenReturn("openai");
        when(mail.name()).thenReturn("resend");
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(true, true, true), llm, mail, env("prod")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void testAutomationRejectsPaidAdapters() {
        var real = mock(OpenAiLlmProvider.class);
        when(real.name()).thenReturn("openai");
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(true, false, false), real, mail, env("test")))
                .isInstanceOf(IllegalStateException.class);
        var resend = mock(ResendMailProvider.class);
        when(resend.name()).thenReturn("resend");
        assertThatThrownBy(() -> SchedulerConfig.validate(flags(false, true, false), llm, resend, env("test")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recoveryCanRunWithOnlyOneConfiguredProvider() {
        when(llm.name()).thenReturn("fake");
        SchedulerConfig.validate(flags(false, false, true), llm, mail, env("test"));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 999, 3600001})
    void invalidPollIntervalsFailEarly(long interval) {
        assertThatThrownBy(() -> new SchedulerProperties(null, null, new SchedulerProperties.Recovery(true, interval)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
