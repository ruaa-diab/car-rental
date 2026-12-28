package com.autora.rental.booking;

import com.autora.rental.branch.Branch;
import com.autora.rental.branch.BranchRepository;
import com.autora.rental.car.Car;
import com.autora.rental.car.CarRepository;
import com.autora.rental.car.CarType;
import com.autora.rental.car.FuelType;
import com.autora.rental.car.TransmissionType;
import com.autora.rental.notification.NotificationService;
import com.autora.rental.user.Role;
import com.autora.rental.user.User;
import com.autora.rental.user.UserRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DirtiesContext // close the connections before the database stops
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=create-drop", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // every booking gets its own transaction, like in the real app
class BookingServiceTest {

    private static final LocalDate MONDAY = LocalDate.now().plusDays(30);

    private static EmbeddedPostgres postgres;

    @SpringBootConfiguration
    @EntityScan(basePackages = "com.autora.rental")
    @EnableJpaRepositories(basePackages = "com.autora.rental")
    @Import({BookingService.class, NotificationService.class})
    static class TestConfig {
    }

    @Autowired
    BookingService bookingService;
    @Autowired
    NotificationService notificationService;
    @Autowired
    BookingRepository bookingRepository;
    @Autowired
    CarRepository carRepository;
    @Autowired
    BranchRepository branchRepository;
    @Autowired
    UserRepository userRepository;

    private Branch branch;
    private User customer;
    private static int userCount = 0;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws IOException {
        if (postgres == null) {
            postgres = EmbeddedPostgres.start();
        }
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
    }

    @BeforeEach
    void setUp() {
        branch = branchRepository.save(Branch.builder().name("Downtown").address("Main street").build());
        customer = newUser();
    }

    @Test
    void fiftyCustomersWantTheLastCar_onlyOneGetsIt() throws Exception {
        Car car = newCar(1);
        List<User> customers = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            customers.add(newUser());
        }

        AtomicInteger booked = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(50);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(50);
        for (User user : customers) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(); // everyone presses Book at the same moment
                    book(car, user, MONDAY, MONDAY.plusDays(3));
                    booked.incrementAndGet();
                } catch (Exception e) {
                    // refused
                }
            });
        }
        ready.await();
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));

        int saved = bookingRepository.findOverlappingBookings(car.getId(), MONDAY, MONDAY.plusDays(3)).size();
        System.out.println("50 customers, 1 car: " + booked.get() + " booked, " + saved + " saved in the database");
        assertEquals(1, saved);
        assertEquals(1, booked.get());
    }

    @Test
    void aBookingInOneWeekDoesNotBlockAnotherWeek() {
        Car car = newCar(1);
        book(car, customer, MONDAY, MONDAY.plusDays(3));

        assertTrue(bookingService.isCarAvailable(car.getId(), MONDAY.plusDays(14), MONDAY.plusDays(17)));
    }

    @Test
    void twoCarsCanBeBookedForTheSameDaysButNotThree() {
        Car car = newCar(2);
        book(car, customer, MONDAY, MONDAY.plusDays(3));
        book(car, newUser(), MONDAY, MONDAY.plusDays(3));

        assertThrows(CarNotAvailableException.class, () -> book(car, newUser(), MONDAY, MONDAY.plusDays(3)));
    }

    @Test
    void cancellingFreesTheDates() {
        Car car = newCar(1);
        Booking booking = book(car, customer, MONDAY, MONDAY.plusDays(3));
        assertFalse(bookingService.isCarAvailable(car.getId(), MONDAY, MONDAY.plusDays(3)));

        bookingService.cancelBooking(booking.getId(), "changed my mind");

        assertTrue(bookingService.isCarAvailable(car.getId(), MONDAY, MONDAY.plusDays(3)));
    }

    @Test
    void nightlyJobMovesTheCarOutAndBack() {
        LocalDate today = LocalDate.now();
        Car car = newCar(1);
        Booking booking = book(car, customer, today, today.plusDays(2));

        bookingService.updateBookingStatuses();
        assertEquals(BookingStatus.ACTIVE, bookingService.getBookingById(booking.getId()).getStatus());
        assertEquals(0, carRepository.findById(car.getId()).orElseThrow().getAvailableQuantity());

        // pretend the trip ended yesterday, and someone else picks the car up today
        Booking active = bookingService.getBookingById(booking.getId());
        active.setPickupDate(today.minusDays(3));
        active.setReturnDate(today.minusDays(1));
        bookingRepository.save(active);
        Booking next = bookingRepository.save(Booking.builder()
                .user(newUser()).car(car).pickupBranch(branch).returnBranch(branch)
                .pickupDate(today).returnDate(today.plusDays(1))
                .pricePerDay(BigDecimal.valueOf(100))
                .build());

        bookingService.updateBookingStatuses();
        assertEquals(BookingStatus.COMPLETED, bookingService.getBookingById(booking.getId()).getStatus());
        assertEquals(BookingStatus.ACTIVE, bookingService.getBookingById(next.getId()).getStatus());
        assertEquals(0, carRepository.findById(car.getId()).orElseThrow().getAvailableQuantity());
    }

    @Test
    void customersCanOnlyOpenTheirOwnBookings() {
        Booking booking = book(newCar(1), customer, MONDAY, MONDAY.plusDays(3));
        User employee = User.builder().id(-1L).role(Role.EMPLOYEE).build();

        assertDoesNotThrow(() -> bookingService.checkAccess(booking, customer));
        assertDoesNotThrow(() -> bookingService.checkAccess(booking, employee));
        assertThrows(AccessDeniedException.class, () -> bookingService.checkAccess(booking, newUser()));
    }

    @Test
    void customersCanOnlyDeleteTheirOwnNotifications() {
        book(newCar(1), customer, MONDAY, MONDAY.plusDays(3)); // sends a confirmation
        Long id = notificationService.getUserNotifications(customer.getId()).get(0).getId();

        assertThrows(AccessDeniedException.class, () -> notificationService.deleteNotification(id, newUser().getId()));

        notificationService.deleteNotification(id, customer.getId());
        assertTrue(notificationService.getUserNotifications(customer.getId()).isEmpty());
    }

    private Booking book(Car car, User user, LocalDate from, LocalDate to) {
        return bookingService.createBooking(BookingRequest.builder()
                .carId(car.getId())
                .pickupBranchId(branch.getId())
                .returnBranchId(branch.getId())
                .pickupDate(from)
                .returnDate(to)
                .cardNumber("4111111111111111")
                .cardHolderName("Test Customer")
                .cardBrand("VISA")
                .expiryDate("12/30")
                .cvv("123")
                .build(), user.getId());
    }

    private Car newCar(int quantity) {
        return carRepository.save(Car.builder()
                .name("Tesla Model 3").brand("Tesla").model("Model 3")
                .type(CarType.ELECTRIC).transmission(TransmissionType.AUTOMATIC).fuel(FuelType.ELECTRIC)
                .pricePerDay(BigDecimal.valueOf(100))
                .totalQuantity(quantity)
                .build());
    }

    private User newUser() {
        return userRepository.save(User.builder()
                .fullName("Test Customer")
                .email("customer" + (++userCount) + "@test.com")
                .role(Role.USER)
                .build());
    }
}
