package com.example.carsharing.service.impl;

import com.example.carsharing.dto.payment.CreatePaymentSessionRequestDto;
import com.example.carsharing.dto.payment.PaymentResponseDto;
import com.example.carsharing.exceptions.EntityNotFoundException;
import com.example.carsharing.exceptions.PaymentException;
import com.example.carsharing.mapper.PaymentMapper;
import com.example.carsharing.model.Payment;
import com.example.carsharing.model.Rental;
import com.example.carsharing.model.User;
import com.example.carsharing.repository.PaymentRepository;
import com.example.carsharing.repository.RentalRepository;
import com.example.carsharing.service.NotificationService;
import com.example.carsharing.service.PaymentService;
import com.stripe.Stripe;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {
    private static final BigDecimal FINE_MULTIPLIER = BigDecimal.valueOf(1.5);
    private static final BigDecimal CENTS_IN_DOLLAR = BigDecimal.valueOf(100);

    @Value("${stripe.secret.key}")
    private String stripeSecretKey;

    private final PaymentRepository paymentRepository;
    private final RentalRepository rentalRepository;
    private final PaymentMapper paymentMapper;
    private final NotificationService notificationService;

    @PostConstruct
    public void init() {
        Stripe.apiKey = stripeSecretKey;
    }

    @Override
    @Transactional
    public PaymentResponseDto createSession(
            CreatePaymentSessionRequestDto requestDto,
            UriComponentsBuilder uriComponentsBuilder,
            Authentication authentication
    ) {
        Rental rental = rentalRepository.findById(requestDto.getRentalId())
                .orElseThrow(() -> new EntityNotFoundException(
                        "Rental not found with id: " + requestDto.getRentalId()));

        User currentUser = (User) authentication.getPrincipal();
        if (currentUser.getRole() != User.Role.MANAGER
                && !rental.getUser().getId().equals(currentUser.getId())) {
            throw new AccessDeniedException("You don't have access to this rental");
        }
        BigDecimal amountToPay = calculateAmount(rental, requestDto.getPaymentType());

        String successUrl = uriComponentsBuilder.cloneBuilder()
                .replacePath("/payments/success/")
                .queryParam("session_id", "{CHECKOUT_SESSION_ID}")
                .build().toUriString();

        String cancelUrl = uriComponentsBuilder.cloneBuilder()
                .replacePath("/payments/cancel/")
                .build().toUriString();

        long stripeAmount = amountToPay.multiply(CENTS_IN_DOLLAR).longValue();

        SessionCreateParams params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(successUrl)
                .setCancelUrl(cancelUrl)
                .addLineItem(
                        SessionCreateParams.LineItem.builder()
                                .setQuantity(1L)
                                .setPriceData(
                                        SessionCreateParams.LineItem.PriceData.builder()
                                                .setCurrency("usd")
                                                .setUnitAmount(stripeAmount)
                                                .setProductData(
                                                        SessionCreateParams.LineItem.PriceData
                                                                .ProductData.builder()
                                                                .setName(requestDto.getPaymentType()
                                                                        == Payment.Type.FINE
                                                                        ? "Rental fine"
                                                                        : "Rental payment")
                                                                .build()
                                                )
                                                .build()
                                )
                                .build()
                )
                .build();

        Session session;
        try {
            session = Session.create(params);
        } catch (StripeException e) {
            throw new PaymentException("Failed to create Stripe checkout session", e);
        }

        Payment payment = new Payment();
        payment.setStatus(Payment.Status.PENDING);
        payment.setType(requestDto.getPaymentType());
        payment.setRental(rental);
        payment.setSessionUrl(session.getUrl());
        payment.setSessionId(session.getId());
        payment.setAmountToPay(amountToPay);

        return paymentMapper.toDto(paymentRepository.save(payment));
    }

    @Override
    public Page<PaymentResponseDto> getPayments(
            Long userId,
            Pageable pageable,
            Authentication authentication
    ) {
        User currentUser = (User) authentication.getPrincipal();
        boolean isManager = currentUser.getRole() == User.Role.MANAGER;
        Long targetUserId = isManager ? userId : currentUser.getId();

        Page<Payment> paymentsPage;
        if (targetUserId != null) {
            paymentsPage = paymentRepository.findAllByUserId(targetUserId, pageable);
        } else {
            paymentsPage = paymentRepository.findAll(pageable);
        }

        return paymentsPage.map(paymentMapper::toDto);
    }

    @Override
    @Transactional
    public PaymentResponseDto verifySuccessfulPayment(String sessionId) {
        Payment payment = paymentRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new EntityNotFoundException(
                        "Payment not found for session: " + sessionId));

        try {
            Session session = Session.retrieve(sessionId);
            if ("paid".equalsIgnoreCase(session.getPaymentStatus())) {
                payment.setStatus(Payment.Status.PAID);
                Payment savedPayment = paymentRepository.save(payment);
                notificationService.sendMessage("Successful payment! Rental ID: "
                        + payment.getRental().getId() + ", Amount: $" + payment.getAmountToPay());
                return paymentMapper.toDto(savedPayment);
            }
        } catch (StripeException e) {
            throw new PaymentException("Failed to retrieve Stripe session", e);
        }
        return paymentMapper.toDto(payment);
    }

    private BigDecimal calculateAmount(Rental rental, Payment.Type type) {
        BigDecimal dailyFee = rental.getCar().getDailyFee();
        if (type == Payment.Type.FINE) {
            LocalDate endDate = rental.getActualReturnDate() != null
                    ? rental.getActualReturnDate()
                    : LocalDate.now();
            long overdueDays = ChronoUnit.DAYS.between(rental.getReturnDate(), endDate);
            if (overdueDays <= 0) {
                throw new IllegalStateException("Rental is not overdue, there is no fine to pay");
            }
            return BigDecimal.valueOf(overdueDays)
                    .multiply(dailyFee)
                    .multiply(FINE_MULTIPLIER)
                    .setScale(2, RoundingMode.HALF_UP);
        }

        long rentalDays = ChronoUnit.DAYS.between(
                rental.getRentalDate(),
                rental.getReturnDate()
        );
        return BigDecimal.valueOf(Math.max(1, rentalDays)).multiply(dailyFee);
    }
}
