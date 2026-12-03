package vn.hamhoc.auth.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class EmailCodeDelivery {

    public record Requested(String email, String code, String purpose) {
        @Override
        public String toString() {
            return "EmailCodeDelivery.Requested";
        }
    }

    private static final Logger log = LoggerFactory.getLogger(EmailCodeDelivery.class);

    private final ObjectProvider<JavaMailSender> mailSender;
    private final String from;
    private final Environment environment;

    public EmailCodeDelivery(
            ObjectProvider<JavaMailSender> mailSender,
            @Value("${hamhoc.mail.from:}") String from, Environment environment
    ) {
        this.mailSender = mailSender;
        this.from = from;
        this.environment = environment;
    }

    @Async
    @TransactionalEventListener
    public void deliver(Requested request) {
        try {
            JavaMailSender sender = mailSender.getIfAvailable();
            if (sender == null) {
                if (environment.matchesProfiles("local")) {
                    log.info("Mã email Ham Học (local): {}", request.code());
                } else {
                    log.warn("Chưa cấu hình SMTP để gửi mã email");
                }
                return;
            }
            if (from.isBlank()) {
                log.warn("Chưa cấu hình địa chỉ gửi mã email");
                return;
            }

            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(request.email());
            String action = "verify_email".equals(request.purpose()) ? "xác nhận email" : "đặt lại mật khẩu";
            message.setSubject("Mã " + action + " Ham Học");
            message.setText("Mã " + action + " của bạn: " + request.code()
                    + "\nMã hết hạn sau 10 phút. Nếu bạn không yêu cầu, hãy bỏ qua email này.");
            sender.send(message);
        } catch (RuntimeException exception) {
            // Mail errors can include the recipient or message. Do not log those details.
            log.warn("Không gửi được mã email ({})",
                    exception.getClass().getSimpleName());
        }
    }
}
