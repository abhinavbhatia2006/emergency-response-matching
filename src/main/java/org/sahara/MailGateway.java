package org.sahara;

import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

@Component
class MailGateway {
    private final JavaMailSenderImpl sender=new JavaMailSenderImpl();
    private final String from;

    MailGateway(Environment env) {
        from=env.getProperty("SAHARA_MAIL_FROM","");
        String host=env.getProperty("SAHARA_SMTP_HOST","");
        if (host.isBlank()) return;
        if (from.isBlank()) throw new IllegalArgumentException("Configure SAHARA_MAIL_FROM");
        sender.setHost(host);
        sender.setPort(env.getProperty("SAHARA_SMTP_PORT",Integer.class,587));
        sender.setDefaultEncoding("UTF-8");
        var properties=sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.starttls.enable","true");
        properties.setProperty("mail.smtp.starttls.required","true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity","true");
        for (String timeout:new String[]{"connectiontimeout","timeout","writetimeout"})
            properties.setProperty("mail.smtp."+timeout,"5000");
        String username=env.getProperty("SAHARA_SMTP_USER","");
        if (!username.isBlank()) {
            String password=env.getProperty("SAHARA_SMTP_PASSWORD","");
            if (password.isBlank()) throw new IllegalArgumentException("Configure SAHARA_SMTP_PASSWORD");
            properties.setProperty("mail.smtp.auth","true");
            sender.setUsername(username);
            sender.setPassword(password);
        }
    }

    boolean enabled() {
        return sender.getHost()!=null;
    }

    void send(String recipient,String purpose,String code) {
        var message=new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject(switch(purpose) {
            case "VERIFY" -> "Verify your Sahara email";
            case "RESET" -> "Reset your Sahara password";
            case "UPDATE" -> "Sahara status update";
            default -> throw new IllegalArgumentException();
        });
        message.setText(code==null ? "A submission has changed. Sign in to Sahara to see the latest status."
            : "Enter this code in Sahara within 15 minutes of your request. Never share it.\n\n"+code+
              "\n\nIf you did not request this, ignore this message.");
        sender.send(message);
    }
}
