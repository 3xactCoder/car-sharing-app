package com.example.carsharing.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.carsharing.dto.payment.CreatePaymentSessionRequestDto;
import com.example.carsharing.exceptions.EntityNotFoundException;
import com.example.carsharing.exceptions.PaymentException;
import com.example.carsharing.mapper.PaymentMapper;
import com.example.carsharing.model.Car;
import com.example.carsharing.model.Payment;
import com.example.carsharing.model.Rental;
import com.example.carsharing.model.User;
import com.example.carsharing.repository.PaymentRepository;
import com.example.carsharing.repository.RentalRepository;
import com.example.carsharing.service.impl.PaymentServiceImpl;
import com.stripe.exception.ApiConnectionException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.util.UriComponentsBuilder;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {
    private static final Pageable PAGEABLE = PageRequest.of(0, 10);
    private static final String SESSION_ID = "cs_test_1";

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private RentalRepository rentalRepository;
    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private PaymentServiceImpl paymentService;

    private User customer;
    private Rental rental;

    @BeforeEach
    void setUp() {
        customer = createUser(1L, User.Role.CUSTOMER);
        Car car = new Car();
        car.setDailyFee(new BigDecimal("50.00"));
        rental = new Rental();
        rental.setId(10L);
        rental.setCar(car);
        rental.setUser(customer);
        rental.setRentalDate(LocalDate.now().minusDays(5));
        rental.setReturnDate(LocalDate.now().minusDays(2));
    }

    @Test
    @DisplayName("Create PAYMENT session - rental days multiplied by daily fee")
    void createSession_Payment_SavesPendingPaymentWithTotalPrice() {
        SessionCreateParams params = createSessionAndCaptureParams(Payment.Type.PAYMENT);

        Payment payment = captureSavedPayment();
        assertEquals(0, new BigDecimal("150").compareTo(payment.getAmountToPay()));
        assertEquals(Payment.Status.PENDING, payment.getStatus());
        assertEquals(SESSION_ID, payment.getSessionId());
        assertEquals("https://stripe.test/pay", payment.getSessionUrl());
        assertEquals(15000L, params.getLineItems().get(0).getPriceData().getUnitAmount());
        assertEquals(1L, params.getLineItems().get(0).getQuantity());
        assertEquals("http://localhost/payments/success/?session_id={CHECKOUT_SESSION_ID}",
                params.getSuccessUrl());
        assertEquals("http://localhost/payments/cancel/", params.getCancelUrl());
    }

    @Test
    @DisplayName("Create FINE session - overdue days * daily fee * multiplier")
    void createSession_FineForNotReturnedCar_UsesOverdueDays() {
        createSessionAndCaptureParams(Payment.Type.FINE);

        Payment payment = captureSavedPayment();
        assertEquals(new BigDecimal("150.00"), payment.getAmountToPay());
        assertEquals(Payment.Type.FINE, payment.getType());
    }

    @Test
    @DisplayName("Create FINE session - rejected when rental is not overdue")
    void createSession_FineWithoutOverdue_ThrowsIllegalStateException() {
        rental.setActualReturnDate(rental.getReturnDate());
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));

        assertThrows(IllegalStateException.class, () -> paymentService.createSession(
                createRequest(Payment.Type.FINE), createUriBuilder(), authenticate(customer)));
    }

    @Test
    @DisplayName("Create session - customer can not pay for another user's rental")
    void createSession_AnotherCustomer_ThrowsAccessDeniedException() {
        User stranger = createUser(2L, User.Role.CUSTOMER);
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));

        assertThrows(AccessDeniedException.class, () -> paymentService.createSession(
                createRequest(Payment.Type.PAYMENT), createUriBuilder(), authenticate(stranger)));
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("Create session - unknown rental")
    void createSession_UnknownRental_ThrowsEntityNotFoundException() {
        when(rentalRepository.findById(10L)).thenReturn(Optional.empty());

        assertThrows(EntityNotFoundException.class, () -> paymentService.createSession(
                createRequest(Payment.Type.PAYMENT), createUriBuilder(), authenticate(customer)));
    }

    @Test
    @DisplayName("Create session - Stripe failure is wrapped")
    void createSession_StripeFails_ThrowsPaymentException() {
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));
        try (MockedStatic<Session> sessions = mockStatic(Session.class)) {
            sessions.when(() -> Session.create(any(SessionCreateParams.class)))
                    .thenThrow(new ApiConnectionException("no connection"));

            assertThrows(PaymentException.class, () -> paymentService.createSession(
                    createRequest(Payment.Type.PAYMENT), createUriBuilder(),
                    authenticate(customer)));
        }
    }

    @Test
    @DisplayName("Success callback - paid session marks payment as PAID and notifies")
    void verifySuccessfulPayment_PaidSession_MarksPaid() {
        Payment payment = verifyPaymentWithStripeStatus("paid");

        assertEquals(Payment.Status.PAID, payment.getStatus());
        verify(notificationService).sendMessage(contains("Successful payment"));
    }

    @Test
    @DisplayName("Success callback - unpaid session stays PENDING")
    void verifySuccessfulPayment_UnpaidSession_StaysPending() {
        Payment payment = verifyPaymentWithStripeStatus("unpaid");

        assertEquals(Payment.Status.PENDING, payment.getStatus());
        verify(notificationService, never()).sendMessage(any());
    }

    @Test
    @DisplayName("Get payments - customer sees only own payments")
    void getPayments_Customer_IgnoresRequestedUserId() {
        when(paymentRepository.findAllByUserId(1L, PAGEABLE))
                .thenReturn(new PageImpl<>(List.of(new Payment())));

        assertEquals(1, paymentService.getPayments(99L, PAGEABLE, authenticate(customer))
                .getTotalElements());
    }

    @Test
    @DisplayName("Get payments - manager without filter sees all payments")
    void getPayments_ManagerWithoutUserId_ReturnsAll() {
        User manager = createUser(2L, User.Role.MANAGER);
        when(paymentRepository.findAll(PAGEABLE))
                .thenReturn(new PageImpl<>(List.of(new Payment(), new Payment())));

        assertEquals(2, paymentService.getPayments(null, PAGEABLE, authenticate(manager))
                .getTotalElements());
    }

    private SessionCreateParams createSessionAndCaptureParams(Payment.Type type) {
        Session session = new Session();
        session.setId(SESSION_ID);
        session.setUrl("https://stripe.test/pay");
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));
        try (MockedStatic<Session> sessions = mockStatic(Session.class)) {
            ArgumentCaptor<SessionCreateParams> captor =
                    ArgumentCaptor.forClass(SessionCreateParams.class);
            sessions.when(() -> Session.create(any(SessionCreateParams.class)))
                    .thenReturn(session);
            paymentService.createSession(createRequest(type), createUriBuilder(),
                    authenticate(customer));
            sessions.verify(() -> Session.create(captor.capture()));
            return captor.getValue();
        }
    }

    private Payment captureSavedPayment() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(captor.capture());
        return captor.getValue();
    }

    private Payment verifyPaymentWithStripeStatus(String status) {
        Payment payment = new Payment();
        payment.setStatus(Payment.Status.PENDING);
        payment.setRental(rental);
        payment.setAmountToPay(BigDecimal.TEN);
        Session session = new Session();
        session.setPaymentStatus(status);
        when(paymentRepository.findBySessionId(SESSION_ID)).thenReturn(Optional.of(payment));
        try (MockedStatic<Session> sessions = mockStatic(Session.class)) {
            sessions.when(() -> Session.retrieve(SESSION_ID)).thenReturn(session);
            paymentService.verifySuccessfulPayment(SESSION_ID);
        }
        return payment;
    }

    private CreatePaymentSessionRequestDto createRequest(Payment.Type type) {
        CreatePaymentSessionRequestDto requestDto = new CreatePaymentSessionRequestDto();
        requestDto.setRentalId(10L);
        requestDto.setPaymentType(type);
        return requestDto;
    }

    private UriComponentsBuilder createUriBuilder() {
        return UriComponentsBuilder.fromHttpUrl("http://localhost");
    }

    private User createUser(Long id, User.Role role) {
        User user = new User();
        user.setId(id);
        user.setRole(role);
        return user;
    }

    private Authentication authenticate(User user) {
        return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
    }
}
