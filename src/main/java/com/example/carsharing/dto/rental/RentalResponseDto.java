package com.example.carsharing.dto.rental;

import com.example.carsharing.dto.car.CarDto;
import java.time.LocalDate;
import lombok.Data;

@Data
public class RentalResponseDto {
    private Long id;
    private LocalDate rentalDate;
    private LocalDate returnDate;
    private LocalDate actualReturnDate;
    private Long carId;
    private CarDto car;
    private Long userId;
}
