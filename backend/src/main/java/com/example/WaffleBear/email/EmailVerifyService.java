package com.example.WaffleBear.email;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class EmailVerifyService {
    private final JavaMailSender mailSender;

    @Value("${app.backend-url}")
    private String backendUrl;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    @Async
    public void sendVerificationEmail(String email, String token) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");

            helper.setTo(email);
            helper.setSubject("[WaffleBear] 회원가입 이메일 인증");

            String verificationLink = backendUrl + "/user/verify?token=" + token;

            String htmlContent = String.format(
                    "<h1>WaffleBear 회원가입을 축하합니다.</h1>" +
                            "<p>아래 링크를 클릭하여 인증을 완료해 주세요.</p>" +
                            "<a href='%s'>이메일 인증하기</a>",
                    verificationLink
            );

            helper.setText(htmlContent, true);
            mailSender.send(message);
        } catch (MessagingException e) {
            throw new IllegalStateException("이메일 발송 실패", e);
        }
    }
}
