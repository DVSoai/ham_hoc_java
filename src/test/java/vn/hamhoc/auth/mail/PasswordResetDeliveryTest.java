package vn.hamhoc.auth.mail;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PasswordResetDeliveryTest {

    @Test
    void sendsResetLinkViaConfiguredMailSender() {
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        var sender = mock(JavaMailSender.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        var delivery = new PasswordResetDelivery(
                provider, "support@example.com", "https://example.com/reset?source=email", false);

        var event = new PasswordResetDelivery.Requested("learner@example.com", "secret-reset-token");
        delivery.deliver(event);

        var captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captor.capture());
        assertThat(captor.getValue().getFrom()).isEqualTo("support@example.com");
        assertThat(captor.getValue().getTo()).containsExactly("learner@example.com");
        assertThat(captor.getValue().getText())
                .contains("https://example.com/reset?source=email&token=secret-reset-token");
        assertThat(event.toString()).doesNotContain(event.token(), event.email());
    }
}
