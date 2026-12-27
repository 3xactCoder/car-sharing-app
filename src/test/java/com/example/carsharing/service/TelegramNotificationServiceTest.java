package com.example.carsharing.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.carsharing.service.impl.TelegramNotificationService;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.methods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

class TelegramNotificationServiceTest {
    private FakeTelegramService notificationService;

    @BeforeEach
    void setUp() {
        notificationService = new FakeTelegramService();
        ReflectionTestUtils.setField(notificationService, TelegramNotificationService.class,
                "defaultChatId", "42", String.class);
    }

    @Test
    @DisplayName("Send message to the configured chat")
    void sendMessage_ValidText_SendsToDefaultChat() {
        notificationService.sendMessage("Hello");

        SendMessage sent = notificationService.sentMessages.get(0);
        assertEquals("42", sent.getChatId());
        assertEquals("Hello", sent.getText());
    }

    @Test
    @DisplayName("Telegram failure does not break the business operation")
    void sendMessage_TelegramFails_DoesNotThrow() {
        notificationService.failing = true;

        assertDoesNotThrow(() -> notificationService.sendMessage("Hello"));
    }

    @Test
    @DisplayName("/start command replies with the chat id")
    void onUpdateReceived_StartCommand_RepliesWithChatId() {
        Message message = new Message();
        message.setText("/start");
        message.setChat(new Chat(77L, "private"));
        Update update = new Update();
        update.setMessage(message);

        notificationService.onUpdateReceived(update);

        assertEquals("77", notificationService.sentMessages.get(0).getChatId());
    }

    /** Records messages instead of calling the real Telegram API. */
    private static class FakeTelegramService extends TelegramNotificationService {
        private final List<SendMessage> sentMessages = new ArrayList<>();
        private boolean failing;

        @Override
        public <T extends Serializable, M extends BotApiMethod<T>> T execute(M method)
                throws TelegramApiException {
            if (failing) {
                throw new TelegramApiException("Telegram is unavailable");
            }
            sentMessages.add((SendMessage) method);
            return null;
        }
    }
}
