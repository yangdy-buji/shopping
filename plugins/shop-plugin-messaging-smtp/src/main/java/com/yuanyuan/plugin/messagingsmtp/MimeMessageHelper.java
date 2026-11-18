package com.yuanyuan.plugin.messagingsmtp;

import jakarta.mail.BodyPart;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.UnsupportedEncodingException;

/**
 * 组装邮件：移植自 Spring {@code MimeMessageHelper}（Apache-2.0）里迁移前用到的部分，结构与编码逐项一致（{@code SmtpWireParityTest}）。
 *
 * <ul>
 *   <li>多部分（有 HTML 时）：mixed → related → alternative（纯文本、HTML），与 {@code MULTIPART_MODE_MIXED_RELATED} 相同；
 *   <li>纯文本 {@code text/plain; charset=UTF-8}，HTML {@code text/html;charset=UTF-8}；主题按 UTF-8 编码；
 *   <li>地址严格解析且必须恰好一个，显示名按 UTF-8 重新编码。
 * </ul>
 */
final class MimeMessageHelper {

    private static final String MULTIPART_SUBTYPE_MIXED = "mixed";
    private static final String MULTIPART_SUBTYPE_RELATED = "related";
    private static final String MULTIPART_SUBTYPE_ALTERNATIVE = "alternative";
    private static final String CONTENT_TYPE_ALTERNATIVE = "text/alternative";
    private static final String CONTENT_TYPE_HTML = "text/html";
    private static final String CONTENT_TYPE_CHARSET_SUFFIX = ";charset=";

    private final MimeMessage mimeMessage;
    private final String encoding;
    private final MimeMultipart mimeMultipart;

    MimeMessageHelper(MimeMessage mimeMessage, boolean multipart, String encoding) throws MessagingException {
        this.mimeMessage = mimeMessage;
        this.encoding = encoding;
        if (multipart) {
            MimeMultipart rootMixedMultipart = new MimeMultipart(MULTIPART_SUBTYPE_MIXED);
            mimeMessage.setContent(rootMixedMultipart);
            MimeMultipart nestedRelatedMultipart = new MimeMultipart(MULTIPART_SUBTYPE_RELATED);
            MimeBodyPart relatedBodyPart = new MimeBodyPart();
            relatedBodyPart.setContent(nestedRelatedMultipart);
            rootMixedMultipart.addBodyPart(relatedBodyPart);
            this.mimeMultipart = nestedRelatedMultipart;
        } else {
            this.mimeMultipart = null;
        }
    }

    void setFrom(String from) throws MessagingException {
        mimeMessage.setFrom(parseAddress(from));
    }

    void setTo(String to) throws MessagingException {
        mimeMessage.setRecipient(Message.RecipientType.TO, parseAddress(to));
    }

    void setSubject(String subject) throws MessagingException {
        mimeMessage.setSubject(subject, encoding);
    }

    void setText(String text, boolean html) throws MessagingException {
        if (mimeMultipart != null) {
            MimeBodyPart part = getMainPart();
            if (html) {
                part.setContent(text, CONTENT_TYPE_HTML + CONTENT_TYPE_CHARSET_SUFFIX + encoding);
            } else {
                part.setText(text, encoding);
            }
        } else if (html) {
            mimeMessage.setContent(text, CONTENT_TYPE_HTML + CONTENT_TYPE_CHARSET_SUFFIX + encoding);
        } else {
            mimeMessage.setText(text, encoding);
        }
    }

    void setText(String plainText, String htmlText) throws MessagingException {
        if (mimeMultipart == null) {
            throw new IllegalStateException("Not in multipart mode");
        }
        MimeMultipart messageBody = new MimeMultipart(MULTIPART_SUBTYPE_ALTERNATIVE);
        getMainPart().setContent(messageBody, CONTENT_TYPE_ALTERNATIVE);
        MimeBodyPart plainTextPart = new MimeBodyPart();
        plainTextPart.setText(plainText, encoding);
        messageBody.addBodyPart(plainTextPart);
        MimeBodyPart htmlPart = new MimeBodyPart();
        htmlPart.setContent(htmlText, CONTENT_TYPE_HTML + CONTENT_TYPE_CHARSET_SUFFIX + encoding);
        messageBody.addBodyPart(htmlPart);
    }

    private MimeBodyPart getMainPart() throws MessagingException {
        BodyPart bodyPart = null;
        for (int i = 0; i < mimeMultipart.getCount(); i++) {
            BodyPart bp = mimeMultipart.getBodyPart(i);
            if (bp.getFileName() == null) {
                bodyPart = bp;
            }
        }
        if (bodyPart == null) {
            MimeBodyPart mimeBodyPart = new MimeBodyPart();
            mimeMultipart.addBodyPart(mimeBodyPart);
            bodyPart = mimeBodyPart;
        }
        return (MimeBodyPart) bodyPart;
    }

    private InternetAddress parseAddress(String address) throws MessagingException {
        InternetAddress[] parsed = InternetAddress.parse(address);
        if (parsed.length != 1) {
            throw new AddressException("Illegal address", address);
        }
        InternetAddress raw = parsed[0];
        try {
            return new InternetAddress(raw.getAddress(), raw.getPersonal(), encoding);
        } catch (UnsupportedEncodingException ex) {
            throw new MessagingException("Failed to parse embedded personal name to correct encoding", ex);
        }
    }
}
