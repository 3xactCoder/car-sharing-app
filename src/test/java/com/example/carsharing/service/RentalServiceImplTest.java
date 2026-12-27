package com.example.carsharing.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.carsharing.dto.rental.CreateRentalRequestDto;
import com.example.carsharing.dto.rental.RentalResponseDto;
import com.example.carsharing.exceptions.EntityNotFoundException;
import com.example.carsharing.mapper.RentalMapper;
import com.example.carsharing.model.Car;
import com.example.carsharing.model.Rental;
import com.example.carsharing.model.User;
import com.example.carsharing.repository.CarRepository;
import com.example.carsharing.repository.RentalRepository;
import com.example.carsharing.service.impl.RentalServiceImpl;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@ExtendWith(MockitoExtension.class)
class RentalServiceImplTest {
    private static final Pageable PAGEABLE = PageRequest.of(0, 10);

    @Mock
    private RentalRepository rentalRepository;
    @Mock
    private CarRepository carRepository;
    @Mock
    private RentalMapper rentalMapper;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private RentalServiceImpl rentalService;

    private Car car;
    private User customer;
    private Rental rental;
    private RentalResponseDto responseDto;

    @BeforeEach
    void setUp() {
        car = new Car();
        car.setId(1L);
        car.setBrand("Toyota");
        car.setModel("Camry");
        car.setInventory(2);
        customer = createUser(1L, User.Role.CUSTOMER);
        rental = new Rental();
        rental.setId(10L);
        rental.setCar(car);
        rental.setUser(customer);
        rental.setRentalDate(LocalDate.now());
        rental.setReturnDate(LocalDate.now().plusDays(3));
        responseDto = new RentalResponseDto();
        responseDto.setId(10L);
    }

    @Test
    @DisplayName("Create rental - decreases inventory and sends notification")
    void save_AvailableCar_DecreasesInventoryAndNotifies() {
        CreateRentalRequestDto requestDto = createRequest();
        when(carRepository.findById(1L)).thenReturn(Optional.of(car));
        when(rentalMapper.toEntity(requestDto, car, customer)).thenReturn(rental);
        when(rentalRepository.save(rental)).thenReturn(rental);
        when(rentalMapper.toDto(rental)).thenReturn(responseDto);

        RentalResponseDto actual = rentalService.save(requestDto, authenticate(customer));

        assertEquals(10L, actual.getId());
        assertEquals(1, car.getInventory());
        verify(notificationService).sendMessage(contains("New Rental Created"));
    }

    @Test
    @DisplayName("Create rental - car with zero inventory is rejected")
    void save_NoInventory_ThrowsIllegalStateException() {
        car.setInventory(0);
        when(carRepository.findById(1L)).thenReturn(Optional.of(car));

        assertThrows(IllegalStateException.class,
                () -> rentalService.save(createRequest(), authenticate(customer)));
        verify(rentalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Create rental - unknown car")
    void save_UnknownCar_ThrowsEntityNotFoundException() {
        when(carRepository.findById(1L)).thenReturn(Optional.empty());

        assertThrows(EntityNotFoundException.class,
                () -> rentalService.save(createRequest(), authenticate(customer)));
    }

    @Test
    @DisplayName("Get rentals - customer always gets only own rentals")
    void getRentalsByFilter_Customer_IgnoresRequestedUserId() {
        when(rentalRepository.findByUserIdAndIsActive(1L, true, PAGEABLE))
                .thenReturn(List.of(rental));
        when(rentalMapper.toDto(rental)).thenReturn(responseDto);

        List<RentalResponseDto> actual = rentalService.getRentalsByFilter(
                99L, true, PAGEABLE, authenticate(customer));

        assertEquals(List.of(responseDto), actual);
    }

    @Test
    @DisplayName("Get rentals - manager can filter by any user")
    void getRentalsByFilter_Manager_UsesRequestedUserId() {
        User manager = createUser(2L, User.Role.MANAGER);
        when(rentalRepository.findByUserIdAndIsActive(1L, null, PAGEABLE))
                .thenReturn(List.of(rental));
        when(rentalMapper.toDto(rental)).thenReturn(responseDto);

        List<RentalResponseDto> actual = rentalService.getRentalsByFilter(
                1L, null, PAGEABLE, authenticate(manager));

        assertEquals(1, actual.size());
    }

    @Test
    @DisplayName("Get rental by id - another customer has no access")
    void findById_AnotherCustomer_ThrowsAccessDeniedException() {
        User stranger = createUser(3L, User.Role.CUSTOMER);
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));

        assertThrows(AccessDeniedException.class,
                () -> rentalService.findById(10L, authenticate(stranger)));
    }

    @Test
    @DisplayName("Return rental - sets actual return date and increases inventory")
    void returnRental_ActiveRental_IncreasesInventory() {
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));
        when(rentalRepository.save(rental)).thenReturn(rental);
        when(rentalMapper.toDto(rental)).thenReturn(responseDto);

        rentalService.returnRental(10L, authenticate(customer));

        assertEquals(LocalDate.now(), rental.getActualReturnDate());
        assertEquals(3, car.getInventory());
    }

    @Test
    @DisplayName("Return rental - can not be returned twice")
    void returnRental_AlreadyReturned_ThrowsIllegalStateException() {
        rental.setActualReturnDate(LocalDate.now());
        when(rentalRepository.findById(10L)).thenReturn(Optional.of(rental));

        assertThrows(IllegalStateException.class,
                () -> rentalService.returnRental(10L, authenticate(customer)));
        assertEquals(2, car.getInventory());
    }

    @Test
    @DisplayName("Overdue check - notifies about each rental due tomorrow or earlier")
    void checkOverdueRentals_OverdueExists_SendsDetails() {
        when(rentalRepository.findOverdueRentals(LocalDate.now().plusDays(1)))
                .thenReturn(List.of(rental));

        rentalService.checkOverdueRentals();

        verify(notificationService).sendMessage(contains("Rental ID: 10"));
    }

    @Test
    @DisplayName("Overdue check - reports when nothing is overdue")
    void checkOverdueRentals_NothingOverdue_SendsNoOverdueMessage() {
        when(rentalRepository.findOverdueRentals(any())).thenReturn(List.of());

        rentalService.checkOverdueRentals();

        verify(notificationService).sendMessage("No rentals overdue today!");
    }

    private CreateRentalRequestDto createRequest() {
        CreateRentalRequestDto requestDto = new CreateRentalRequestDto();
        requestDto.setCarId(1L);
        requestDto.setReturnDate(LocalDate.now().plusDays(3));
        return requestDto;
    }

    private User createUser(Long id, User.Role role) {
        User user = new User();
        user.setId(id);
        user.setEmail("user" + id + "@example.com");
        user.setRole(role);
        return user;
    }

    private Authentication authenticate(User user) {
        return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
    }
}
