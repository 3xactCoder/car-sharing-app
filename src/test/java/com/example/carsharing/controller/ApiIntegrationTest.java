package com.example.carsharing.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.carsharing.model.Car;
import com.example.carsharing.model.User;
import com.example.carsharing.repository.CarRepository;
import com.example.carsharing.repository.UserRepository;
import com.example.carsharing.service.NotificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ApiIntegrationTest {
    private static final String PASSWORD = "password123";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private CarRepository carRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @MockBean
    private NotificationService notificationService;

    private User customer;
    private User manager;
    private Car car;

    @BeforeEach
    void setUp() {
        customer = saveUser("customer@example.com", User.Role.CUSTOMER);
        manager = saveUser("manager@example.com", User.Role.MANAGER);
        car = new Car();
        car.setBrand("Toyota");
        car.setModel("Camry");
        car.setType(Car.CarType.SEDAN);
        car.setInventory(1);
        car.setDailyFee(new BigDecimal("50.00"));
        car = carRepository.save(car);
    }

    @Test
    @DisplayName("Health check and API docs are public")
    void publicEndpoints_Anonymous_Ok() throws Exception {
        mockMvc.perform(get("/health")).andExpect(status().isOk());
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.BearerAuth").exists());
        mockMvc.perform(get("/payments/cancel/")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Register, log in and open own profile with the JWT token")
    void registerAndLogin_ValidData_TokenWorks() throws Exception {
        mockMvc.perform(json(post("/register"), Map.of(
                        "email", "new@example.com", "password", PASSWORD,
                        "repeatPassword", PASSWORD, "firstName", "New", "lastName", "User")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.password").doesNotExist());

        String response = mockMvc.perform(json(post("/login"), Map.of(
                        "email", "new@example.com", "password", PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token = objectMapper.readTree(response).get("token").asText();

        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("new@example.com"));
        mockMvc.perform(get("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer broken"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Registration and login errors have proper statuses")
    void registerAndLogin_InvalidData_ReturnsClientErrors() throws Exception {
        mockMvc.perform(json(post("/register"), Map.of("email", "not-an-email")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors").isNotEmpty());
        mockMvc.perform(json(post("/register"), Map.of(
                        "email", customer.getEmail(), "password", PASSWORD,
                        "repeatPassword", PASSWORD, "firstName", "A", "lastName", "B")))
                .andExpect(status().isConflict());
        mockMvc.perform(json(post("/login"), Map.of(
                        "email", customer.getEmail(), "password", "wrong-password")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Everyone can read cars")
    void getCars_Anonymous_Ok() throws Exception {
        mockMvc.perform(get("/cars")).andExpect(status().isOk());
        mockMvc.perform(get("/cars/{id}", car.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.model").value("Camry"));
        mockMvc.perform(get("/cars/{id}", Long.MAX_VALUE)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Only managers can create, update and delete cars")
    void modifyCars_ByRole_ChecksPermissions() throws Exception {
        Map<String, Object> body = Map.of("brand", "BMW", "model", "X5", "type", "SUV",
                "inventory", 3, "dailyFee", 99.99);

        mockMvc.perform(json(post("/cars"), body)).andExpect(status().isUnauthorized());
        mockMvc.perform(json(post("/cars"), body).with(user(customer)))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(post("/cars"), body).with(user(manager)))
                .andExpect(status().isCreated());
        mockMvc.perform(json(put("/cars/{id}", car.getId()), body).with(user(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory").value(3));
        mockMvc.perform(delete("/cars/{id}", car.getId()).with(user(manager)))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("Rent a car, see its details and return it only once")
    void rentalLifecycle_Customer_Works() throws Exception {
        String response = mockMvc.perform(json(post("/rentals"), rentalRequest())
                        .with(user(customer)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.car.brand").value("Toyota"))
                .andExpect(jsonPath("$.car.inventory").value(0))
                .andReturn().getResponse().getContentAsString();
        long rentalId = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(json(post("/rentals"), rentalRequest()).with(user(customer)))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/rentals/?user_id={id}&is_active=true", customer.getId())
                        .with(user(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        mockMvc.perform(get("/rentals").with(user(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        mockMvc.perform(get("/rentals/{id}", rentalId).with(user(customer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.car.model").value("Camry"));
        mockMvc.perform(post("/rentals/{id}/return", rentalId).with(user(customer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.car.inventory").value(1));
        mockMvc.perform(post("/rentals/{id}/return", rentalId).with(user(customer)))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Rentals and payments require authentication")
    void privateEndpoints_Anonymous_Unauthorized() throws Exception {
        mockMvc.perform(get("/rentals")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/payments/")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/payments/").with(user(customer))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("User updates own profile, only a manager changes roles")
    void updateUser_ByRole_ChecksPermissions() throws Exception {
        mockMvc.perform(json(patch("/users/me"), Map.of("firstName", "Jane", "lastName", "Roe"))
                        .with(user(customer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstName").value("Jane"));
        Map<String, Object> role = Map.of("role", "MANAGER");
        mockMvc.perform(json(put("/users/{id}/role", customer.getId()), role)
                        .with(user(customer)))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(put("/users/{id}/role", customer.getId()), role)
                        .with(user(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MANAGER"));
    }

    private Map<String, Object> rentalRequest() {
        return Map.of("carId", car.getId(), "returnDate", LocalDate.now().plusDays(3).toString());
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, Object body)
            throws Exception {
        return builder.contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
    }

    private User saveUser(String email, User.Role role) {
        User user = new User();
        user.setEmail(email);
        user.setFirstName("First");
        user.setLastName("Last");
        user.setPassword(passwordEncoder.encode(PASSWORD));
        user.setRole(role);
        return userRepository.save(user);
    }
}
