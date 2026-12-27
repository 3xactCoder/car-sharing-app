package com.example.carsharing.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import com.example.carsharing.service.impl.TelegramNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

class TelegramNotificationServiceTest {
    private TelegramNotificationService notificationService;

    @BeforeEach
    void setUp() {
        notificationService = spy(new TelegramNotificationService());
        ReflectionTestUtils.setField(notificationService, "defaultChatId", "42");
    }

    @Test
    @DisplayName("Send message to the configured chat")
    void sendMessage_ValidText_SendsToDefaultChat() throws TelegramApiException {
        doReturn(null).when(notificationService).execute(any(SendMessage.class));

        notificationService.sendMessage("Hello");

        SendMessage sent = captureSentMessage();
        assertEquals("42", sent.getChatId());
        assertEquals("Hello", sent.getText());
    }

    @Test
    @DisplayName("Telegram failure does not break the business operation")
    void sendMessage_TelegramFails_DoesNotThrow() throws TelegramApiException {
        doThrow(new TelegramApiException("error"))
                .when(notificationService).execute(any(SendMessage.class));

        assertDoesNotThrow(() -> notificationService.sendMessage("Hello"));
    }

    @Test
    @DisplayName("/start command replies with the chat id")
    void onUpdateReceived_StartCommand_RepliesWithChatId() throws TelegramApiException {
        doReturn(null).when(notificationService).execute(any(SendMessage.class));
        Message message = new Message();
        message.setText("/start");
        message.setChat(new Chat(77L, "private"));
        Update update = new Update();
        update.setMessage(message);

        notificationService.onUpdateReceived(update);

        assertEquals("77", captureSentMessage().getChatId());
    }

    private SendMessage captureSentMessage() throws TelegramApiException {
        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(notificationService).execute(captor.capture());
        return captor.getValue();
    }
}
