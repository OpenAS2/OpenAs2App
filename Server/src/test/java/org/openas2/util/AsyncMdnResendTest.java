package org.openas2.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;

import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeBodyPart;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.openas2.OpenAS2Exception;
import org.openas2.Session;
import org.openas2.message.AS2Message;
import org.openas2.message.FileAttribute;
import org.openas2.message.Message;
import org.openas2.partner.Partnership;
import org.openas2.processor.Processor;
import org.openas2.processor.resender.ResenderModule;
import org.openas2.processor.sender.SenderModule;

/**
 * A resend triggered by an MDN must send the original document.
 * <p>
 * For a synchronous MDN the message object in hand when the resend is requested is the one that was sent,
 * so the first resend can use it as it is. For an asynchronous MDN it is not: the MDN receiver builds a new
 * message whose data is the received MDN. Before the fix the first resend after an asynchronous MDN
 * (retries = 0) used that object, so the partner was sent the MDN, signed and encrypted, instead of the
 * document; only from the second resend on was the persisted original reloaded.
 */
public class AsyncMdnResendTest {

    private static final String MESSAGE_ID = "<20261213101216+0000-369-SENDER_RECEIVER_order.edi>";
    private static final String DOCUMENT = "UNB+UNOC:3+SENDER+RECEIVER+261213:1012+1'UNZ+1+1'";
    private static final String RECEIVED_MDN = "This is the MDN the partner sent back, not the document";

    @TempDir
    Path tempDir;

    private Session session;
    private Processor processor;
    private String pendingFile;

    @BeforeEach
    public void setUp() throws Exception {
        processor = mock(Processor.class);
        when(processor.getParameters()).thenReturn(new HashMap<String, String>());
        // Like DirectoryResenderModule.handle, flag the queued message as a resend
        doAnswer(inv -> { ((Message) inv.getArgument(1)).setIsResend(true); return null; })
                .when(processor).handle(eq(ResenderModule.DO_RESEND), any(Message.class), any());
        session = mock(Session.class);
        when(session.getProcessor()).thenReturn(processor);

        pendingFile = tempDir.resolve("pendingMDN3").resolve("order.edi").toString();
        tempDir.resolve("pendingMDN3").toFile().mkdirs();

        // What the sender module persists when the message is first sent: the message with the document
        AS2Message sent = message();
        sent.setData(part(DOCUMENT));
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(pendingFile + ".object"))) {
            oos.writeObject(sent);
        }
    }

    @Test
    public void firstResendAfterAnAsynchronousMdnSendsTheOriginalDocument() throws Exception {
        AS2Message fromMdnReceiver = message();
        fromMdnReceiver.setData(part(RECEIVED_MDN));

        assertTrue(AS2Util.resend(session, AsyncMdnResendTest.class, SenderModule.DO_SEND, fromMdnReceiver,
                new OpenAS2Exception("negative MDN"), true, false, true));

        Message queued = queuedForResend();
        assertEquals(DOCUMENT, content(queued),
                "the first resend after an asynchronous MDN must carry the original document, not the MDN");
        assertEquals(MESSAGE_ID, queued.getMessageID());
        assertEquals("0", queued.getOption(ResenderModule.OPTION_RETRIES));
        assertTrue(fromMdnReceiver.isResend(), "the flag set on the reloaded original must be copied back to the caller's object, or its files are cleaned up");
    }

    @Test
    public void firstResendForASynchronousMdnKeepsUsingTheMessageInHand() throws Exception {
        // Synchronous MDN: the object in hand is the one that was sent, so nothing is reloaded (unchanged behaviour)
        AS2Message sentAndStillInHand = message();
        sentAndStillInHand.setData(part(DOCUMENT));

        assertTrue(AS2Util.resend(session, AsyncMdnResendTest.class, SenderModule.DO_SEND, sentAndStillInHand,
                new OpenAS2Exception("negative MDN"), true, false));

        assertSame(sentAndStillInHand, queuedForResend());
    }

    private Message queuedForResend() throws Exception {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(processor).handle(eq(ResenderModule.DO_RESEND), captor.capture(), any());
        return captor.getValue();
    }

    private AS2Message message() {
        AS2Message msg = new AS2Message();
        msg.setMessageID(MESSAGE_ID);
        Partnership partnership = msg.getPartnership();
        partnership.setName("sender-to-receiver");
        partnership.getAttributes().put(Partnership.PA_RESEND_MAX_RETRIES, "5");
        partnership.getAttributes().put(Partnership.PA_RESEND_REQUIRES_NEW_MESSAGE_ID, "false");
        msg.setAttribute(FileAttribute.MA_PENDINGFILE, pendingFile);
        msg.setAttribute(FileAttribute.MA_PENDINGINFO, pendingFile + ".info");
        msg.setOption(ResenderModule.OPTION_RETRIES, "0");
        return msg;
    }

    private static MimeBodyPart part(String text) throws Exception {
        InternetHeaders headers = new InternetHeaders();
        headers.addHeader("Content-Type", "application/edifact");
        return new MimeBodyPart(headers, text.getBytes(StandardCharsets.US_ASCII));
    }

    private static String content(Message msg) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        msg.getData().getInputStream().transferTo(out);
        return out.toString(StandardCharsets.US_ASCII);
    }
}
