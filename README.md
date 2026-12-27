# Car Sharing Service

An online management system for car rentals. It replaces paper records and cash-only payments:
customers can browse cars, rent and return them and pay by card, while managers control the fleet,
see who has not returned a car on time and get notifications in Telegram.

## Technologies

- Java 17, Spring Boot 3.2 (Web, Data JPA, Security, Validation)
- JWT authentication
- PostgreSQL, Hibernate, Liquibase
- Stripe API (`stripe-java`) for payments
- Telegram Bot API for notifications
- MapStruct, Lombok
- Swagger / OpenAPI (springdoc)
- JUnit 5, Mockito, MockMvc, H2, JaCoCo
- Docker, Docker Compose
- Maven, Checkstyle, GitHub Actions

## Architecture

```mermaid
flowchart LR
    Client[Client / Swagger UI] --> Security[Spring Security + JWT]
    Security --> Controllers --> Services
    Services --> Repositories --> DB[(PostgreSQL)]
    Services --> Stripe[Stripe API]
    Services --> Telegram[Telegram Bot API]
    Scheduler[Daily scheduler] --> Services
```

### Models

| Model   | Fields                                                               |
|---------|----------------------------------------------------------------------|
| Car     | model, brand, type (`SEDAN`, `SUV`, `HATCHBACK`, `UNIVERSAL`), inventory, daily fee |
| User    | email, first name, last name, password, role (`MANAGER`, `CUSTOMER`) |
| Rental  | rental date, return date, actual return date, car, user              |
| Payment | status (`PENDING`, `PAID`), type (`PAYMENT`, `FINE`), rental, session URL, session id, amount to pay |

## API

| Method | Endpoint                             | Access        | Description                                   |
|--------|--------------------------------------|---------------|-----------------------------------------------|
| POST   | `/register`                          | Everyone      | Register a new user                           |
| POST   | `/login`                             | Everyone      | Get a JWT token                               |
| GET    | `/users/me`                          | Authenticated | Get my profile                                |
| PATCH  | `/users/me`                          | Authenticated | Update my profile                             |
| PUT    | `/users/{id}/role`                   | Manager       | Update user role                              |
| GET    | `/cars`, `/cars/{id}`                | Everyone      | List cars, get car details                    |
| POST   | `/cars`                              | Manager       | Add a car                                     |
| PUT    | `/cars/{id}`                         | Manager       | Update a car and its inventory                |
| DELETE | `/cars/{id}`                         | Manager       | Delete a car (soft delete)                    |
| POST   | `/rentals`                           | Authenticated | Rent a car, inventory decreases by 1          |
| GET    | `/rentals/?user_id=...&is_active=...`| Authenticated | List rentals                                  |
| GET    | `/rentals/{id}`                      | Authenticated | Get rental with car details                   |
| POST   | `/rentals/{id}/return`               | Authenticated | Return a car, inventory increases by 1        |
| GET    | `/payments/?user_id=...`             | Authenticated | List payments                                 |
| POST   | `/payments/`                         | Authenticated | Create a Stripe payment session               |
| GET    | `/payments/success/`                 | Everyone      | Stripe redirect: check and confirm a payment  |
| GET    | `/payments/cancel/`                  | Everyone      | Stripe redirect: payment can be made later    |
| GET    | `/health`                            | Everyone      | Health check                                  |

Customers see only their own rentals and payments. Managers see everything and can filter by `user_id`.

### Business rules

- A car with zero inventory can not be rented, a rental can not be returned twice.
- `PAYMENT` amount = rental days × daily fee (at least one day).
- `FINE` amount = overdue days × daily fee × 1.5. It is available only for overdue rentals.
- Telegram notifications are sent when a rental is created or returned and when a payment succeeds.
- Every day at 09:00 (Europe/Kyiv) the app checks rentals whose return date is tomorrow or earlier
  and reports each of them, or sends "No rentals overdue today!".

## How to run

### 1. Configure the environment

You need a [Stripe](https://dashboard.stripe.com/test/apikeys) test secret key and a Telegram bot
created with [@BotFather](https://t.me/BotFather).

```bash
git clone https://github.com/3xactCoder/car-sharing-app.git
cd car-sharing-app
cp .env.sample .env
```

Fill in `.env`:

| Variable                                             | Description                                  |
|------------------------------------------------------|----------------------------------------------|
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`  | Database created by Docker Compose           |
| `JWT_SECRET`                                         | Random string, at least 32 characters        |
| `JWT_EXPIRATION`                                     | Token lifetime in milliseconds               |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_BOT_NAME`            | Bot credentials from BotFather               |
| `TELEGRAM_CHAT_ID`                                   | Send `/start` to the bot to get the chat id  |
| `STRIPE_SECRET_KEY`                                  | Stripe test key (`sk_test_...`)              |
| `SPRING_DATASOURCE_*`                                | Only for running the app without Docker      |

`.env` is ignored by Git, so secrets never get into the repository.

### 2. Start with Docker

```bash
docker compose up --build
```

- API: http://localhost:8088
- Swagger UI: http://localhost:8088/swagger-ui.html

### 3. Try it

1. Register with `POST /register` and get a token with `POST /login`.
2. In Swagger UI click **Authorize** and paste the token.
3. New users are customers. To get the first manager, change the role in the database and
   use your `POSTGRES_USER` and `POSTGRES_DB` values:

   ```bash
   docker exec -it car_sharing_db psql -U postgres -d car_sharing_db \
     -c "UPDATE users SET role = 'MANAGER' WHERE email = 'you@example.com';"
   ```

4. Add a car as a manager, rent it and create a payment session. Open `sessionUrl` and pay with
   the Stripe test card `4242 4242 4242 4242`, any future date and any CVC.

## Tests

```bash
mvn clean verify
```

The command runs Checkstyle, unit tests and API integration tests on an in-memory H2 database.
Docker is not required. The build fails if line coverage is below 60%; the JaCoCo report is saved to
`target/site/jacoco/index.html`. The same command runs in GitHub Actions for every pull request.
