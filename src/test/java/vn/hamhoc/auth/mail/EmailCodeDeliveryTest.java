package vn.hamhoc.auth.mail;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailCodeDeliveryTest {

    @Test
    void sendsSixDigitCodeViaConfiguredMailSender() {
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        var sender = mock(JavaMailSender.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        var delivery = new EmailCodeDelivery(
                provider, "support@example.com", new MockEnvironment());

        var event = new EmailCodeDelivery.Requested("learner@example.com", "012345", "reset_password");
        delivery.deliver(event);

        var captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captor.capture());
        assertThat(captor.getValue().getFrom()).isEqualTo("support@example.com");
        assertThat(captor.getValue().getTo()).containsExactly("learner@example.com");
        assertThat(captor.getValue().getText())
                .contains("012345");
        assertThat(event.toString()).doesNotContain(event.code(), event.email());
    }
}
