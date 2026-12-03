package vn.hamhoc.auth.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class PasswordResetDelivery {

    public record Requested(String email, String token) {
        @Override
        public String toString() {
            return "PasswordResetDelivery.Requested";
        }
    }

    private static final Logger log = LoggerFactory.getLogger(PasswordResetDelivery.class);

    private final ObjectProvider<JavaMailSender> mailSender;
    private final String from;
    private final String resetUrl;
    private final boolean logResetLinks;

    public PasswordResetDelivery(
            ObjectProvider<JavaMailSender> mailSender,
            @Value("${hamhoc.mail.from:}") String from,
            @Value("${hamhoc.mail.reset-url:hamhoc://reset-password}") String resetUrl,
            @Value("${hamhoc.mail.log-reset-links:false}") boolean logResetLinks
    ) {
        this.mailSender = mailSender;
        this.from = from;
        this.resetUrl = resetUrl;
        this.logResetLinks = logResetLinks;
    }

    @Async
    @TransactionalEventListener
    public void deliver(Requested request) {
        try {
            String link = UriComponentsBuilder.fromUriString(resetUrl)
                    .replaceQueryParam("token", request.token())
                    .build().toUriString();
            JavaMailSender sender = mailSender.getIfAvailable();
            if (sender == null) {
                if (logResetLinks) {
                    log.info("Liên kết đặt lại mật khẩu (local): {}", link);
                } else {
                    log.warn("Chưa cấu hình SMTP để gửi email đặt lại mật khẩu");
                }
                return;
            }
            if (from.isBlank()) {
                log.warn("Chưa cấu hình địa chỉ gửi email đặt lại mật khẩu");
                return;
            }

            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(request.email());
            message.setSubject("Đặt lại mật khẩu Ham Học");
            message.setText("Mở liên kết sau để đặt lại mật khẩu trong vòng 30 phút:\n"
                    + link + "\nNếu bạn không yêu cầu đặt lại mật khẩu, hãy bỏ qua email này.");
            sender.send(message);
        } catch (RuntimeException exception) {
            // Mail errors can include the recipient or message. Do not log those details.
            log.warn("Không gửi được email đặt lại mật khẩu ({})",
                    exception.getClass().getSimpleName());
        }
    }
}
