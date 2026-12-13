package org.peekaboot.testingapp.messaging;

import io.micrometer.observation.annotation.Observed;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Mails a customer the confirmation of their order; {@code @Observed} because Boot gives a mail send no span. */
@Component
@ConditionalOnMessaging
public class ConfirmationMailer {

    private final JavaMailSender mailSender;

    public ConfirmationMailer(JavaMailSender mailSender) {

        this.mailSender = mailSender;
    }

    @Observed(name = "order.confirmation.mail", contextualName = "order.confirmation.mail")
    public void sendConfirmation(OrderPlaced message) {

        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom("orders@example.com");
        mail.setTo("customer-" + message.customerId() + "@example.com");
        mail.setSubject("Order " + message.reference() + " confirmed");
        mail.setText("We are packing " + message.quantity() + " x " + message.sku() + " for you.");
        mailSender.send(mail);
    }
}
