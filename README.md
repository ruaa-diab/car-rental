# Autora

A car rental platform with a Spring Boot backend and a Flutter app.

One app serves four kinds of people:

| Role | What they do |
|---|---|
| Customer | searches cars, books and cancels, saves favorites, finds branches on a map |
| Field employee | gets tasks, inspects cars at pickup and return, takes photos |
| Manager | follows bookings, the fleet, revenue and employee performance |
| Admin | manages cars, branches, employees and customers |

96 REST endpoints, 39 screens.

## What happens when someone books

```mermaid
stateDiagram-v2
  direction LR
  [*] --> Upcoming: dates are free,<br/>price calculated
  Upcoming --> Cancelled: customer cancels
  Upcoming --> Active: pickup day
  Active --> Completed: return date passed
  Cancelled --> [*]
  Completed --> [*]
```

Before saving a booking, the backend looks for others on the same car whose dates overlap. If every car of that model is taken for those days, the booking is refused with a 409.

The price comes from the car's daily rate and the number of days, and it's stored with the booking, so changing a car's price later doesn't change old bookings.

A job runs every night at midnight. It closes the bookings that ended, puts those cars back and notifies the customer, then starts the bookings whose pickup day has come.

Payments are simulated. No card is ever charged, and only the last four digits are stored.

## Two people, one car

Two customers can press Book for the last car at the same moment. The backend locks the car's row while it checks the dates and saves, so requests for the same car wait for each other. In a test with 50 customers booking the last car together, one gets it and the other 49 are refused. Bookings for other cars don't wait.

Availability is checked by dates, so a car booked for next month can still be rented today.

The tests are in `BookingServiceTest` and run on a real PostgreSQL. You don't need to install one for them:

```bash
cd car-rental-backend
mvn test
```

## Security

Login returns a JWT that the app sends with every request. Tokens are also saved in the database, so logging out really ends the session instead of waiting for the token to expire. Roles are checked on the endpoints themselves, for example only managers and admins can open the reports. Customers can only open and cancel their own bookings, and nobody can touch another person's notifications.

## Built with

| | |
|---|---|
| Backend | Java 17, Spring Boot 3.2, Spring Security, Spring Data JPA, Maven |
| Database | PostgreSQL |
| App | Flutter, Provider, Google Maps |

## Running it

You need Java 17, Maven, PostgreSQL and the Flutter SDK.

**Backend**

1. Create a PostgreSQL database called `autora_rental`.
2. Put your database username and password in `car-rental-backend/src/main/resources/application.properties`.
3. Start it:

```bash
cd car-rental-backend
mvn spring-boot:run
```

It runs on http://localhost:9090. The first start adds sample cars, branches and accounts for a customer, employees and managers, so there's something to look at. The accounts are in `config/DataInitializer.java`, and they're only meant for your own machine.

**App**

```bash
cd rental_app_customer_UI
flutter pub get
flutter run
```

The app expects an Android emulator, where `10.0.2.2` means your computer. For a real phone, change `baseUrl` in `lib/core/services/api_service.dart` to your computer's address. The map also needs your own Google Maps key.

## Where things are

```
car-rental-backend/src/main/java/com/autora/rental/
├── booking/        availability, prices, the nightly job
├── car/ branch/    the fleet and where it is
├── inspection/     pickup and return checks with photos
├── employee/ task/ who does what
├── report/         revenue, fleet use, performance
├── notification/ favorite/ payment/ upload/
└── jwt/ token/ config/   login and roles

rental_app_customer_UI/lib/
├── core/           API calls, models, theme, shared widgets
└── features/       auth, mainApp, booking, employee, admin
```

## What I'd add next

- Tests for the inspections and the reports
- Docker Compose, so the backend and database start with one command
- A real payment provider in test mode
