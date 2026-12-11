package vn.medipass;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class EmailOtpSender {
    private final ObjectProvider<JavaMailSender> mailSenders;
    private final String from;
    private final String host;

    EmailOtpSender(ObjectProvider<JavaMailSender> mailSenders,
                   @Value("${medipass.mail-from:no-reply@medipass.local}") String from,
                   @Value("${spring.mail.host:}") String host) {
        this.mailSenders = mailSenders;
        this.from = from;
        this.host = host;
    }

    void send(String recipient, String code, String purpose) {
        if (host.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Email OTP is not configured. Configure SMTP before enabling account registration."
            );
        }
        JavaMailSender sender = mailSenders.getIfAvailable();
        if (sender == null) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Email OTP is not configured. Configure SMTP before enabling account registration."
            );
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject("MediPass - verification code");
        message.setText("Your MediPass " + purpose + " code is " + code
            + ". It expires in 10 minutes. If you did not request it, ignore this email.");
        try {
            sender.send(message);
        } catch (MailException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Could not deliver the verification email.", error);
        }
    }
}
