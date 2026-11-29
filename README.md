# 🚀 SeatSurge – High-Concurrency Ticket Booking Platform

**SeatSurge** is a distributed, high-concurrency ticket-booking platform designed to handle the challenges of high-demand ticket sales. It focuses on preventing double bookings, managing simultaneous reservations, handling backend failures, and maintaining a reliable booking experience under heavy traffic.

The platform uses a load-balanced backend architecture with Redis-based coordination to ensure that multiple backend instances operate on shared booking state.

## 🎯 Problem Statement

During high-demand ticket sales, thousands of users may attempt to reserve the same seats simultaneously. Traditional booking systems can struggle with:

- Double booking of seats.
- Race conditions during concurrent reservations.
- Excessive traffic and bot requests.
- Backend server crashes during active bookings.
- Duplicate payment or checkout processing.
- Interrupted real-time seat availability updates.

**SeatSurge aims to address these challenges through distributed coordination, intelligent request routing, and fault-tolerant backend services.**

## ✨ Key Features

- **Concurrency Management:** Handles simultaneous booking requests using shared Redis-based coordination.
- **Double Booking Prevention:** Ensures competing reservation requests do not successfully claim the same seat.
- **Load Balancing:** Distributes incoming API requests across multiple healthy backend instances.
- **Automatic Failover:** Redirects requests when a backend instance becomes unavailable.
- **Health Monitoring:** Continuously monitors backend instance health.
- **Real-Time Seat Updates:** Uses Server-Sent Events (SSE) to stream seat availability updates.
- **Safe Request Retries:** Uses idempotency keys to prevent unsafe duplicate checkout execution.
- **Graceful Outage Handling:** Provides meaningful service-unavailable responses when all backend instances are down.
- **Performance Testing:** Includes self-tests and load-testing utilities to validate gateway behaviour.

## 🏗️ System Architecture

SeatSurge follows a distributed architecture consisting of a frontend, API gateway, multiple backend instances, and shared data services.

```text
                  USERS
                    |
                    v
              React Frontend
                    |
                    v
             FastAPI Gateway
                 :8080
                    |
           Load Balancing
                    |
          +---------+---------+
          |                   |
          v                   v
    Spring Boot App 1   Spring Boot App 2
        :8081               :8082
          |                   |
          +---------+---------+
                    |
              Shared State
                    |
             +------+------+
             |             |
             v             v
           Redis       PostgreSQL
```

### Architecture Components

| Component | Responsibility |
|---|---|
| React | User interface and booking experience |
| FastAPI | Central entry point and request routing |
| Spring Boot | Booking and backend business logic |
| Redis | Shared state and coordination across instances |
| PostgreSQL | Persistent relational data storage |

**Important:** The gateway handles routing and failover. Booking coordination, locking, queueing, and rate limiting belong to the Spring Boot backend and its shared Redis state.

## 🛠️ Technology Stack

| Technology | Purpose |
|---|---|
| React | Frontend |
| FastAPI | API Gateway |
| Python | Gateway implementation |
| Java 17 | Backend development |
| Spring Boot 3.5.6 | Backend framework |
| Redis | Distributed coordination |
| PostgreSQL | Database |
| H2 | Runtime database dependency |
| Uvicorn | ASGI server |
| Maven | Java dependency and build management |
| Server-Sent Events | Real-time updates |

## 📂 Repository Structure

```text
Seat_Surge/
│
├── seatsurge-backend/
│   ├── pom.xml
│   └── src/
│       └── main/
│
├── seatsurge-gateway/
│   ├── app/
│   ├── tools/
│   │   ├── selftest.py
│   │   └── loadtest.py
│   ├── requirements.txt
│   ├── run.sh
│   ├── run.bat
│   ├── run_stubs.sh
│   └── run_stubs.bat
│
└── README.md
```

## ⚙️ Getting Started

### Prerequisites

Make sure you have the following installed:

- Python 3.10+
- Java 17+
- Maven
- Redis
- PostgreSQL
- Node.js and npm (for the React frontend)

### 1. Clone the Repository

```bash
git clone https://github.com/SaiCharan0417/Seat_Surge.git

cd Seat_Surge
```

### 2. Set Up the FastAPI Gateway

```bash
cd seatsurge-gateway

pip install -r requirements.txt
```

### 3. Build the Frontend

The gateway expects the React frontend to be available in the sibling `seatsurge-frontend` directory.

Set the frontend environment variable:

```env
VITE_USE_MOCK=false
```

Build the frontend:

```bash
cd ../seatsurge-frontend

npm install
npm run build
```

### 4. Start Backend Instances

Start two Spring Boot backend instances on ports `8081` and `8082`, configured to use the shared Redis and database services.

Ensure that the Spring Boot Actuator health endpoint is available at:

```text
/actuator/health
```

### 5. Start the Gateway

Return to the gateway directory.

**Windows:**

```bash
run.bat
```

**Linux / macOS / WSL:**

```bash
./run.sh
```

The gateway will start at:

```text
http://localhost:8080
```

The gateway serves the React frontend and routes API requests through the same origin.

### 6. Run Without a Backend

To test the gateway independently, start its mock backend instances.

**Windows:**

```bash
run_stubs.bat
```

**Linux / macOS / WSL:**

```bash
./run_stubs.sh
```

This allows you to explore gateway routing and failover without starting the actual Spring Boot services.

## 🧪 Testing & Performance

SeatSurge includes testing utilities to verify the gateway's reliability.

### Gateway Self-Test

```bash
python tools/selftest.py
```

The self-test covers:

- Round-robin load balancing.
- Request and header forwarding.
- Backend instance failure and recovery.
- Server-Sent Events streaming.
- Total backend outage handling.
- Safe handling of non-idempotent POST requests.
- Frontend static file serving.

The included self-test is designed to run against isolated mock backend instances.

### Load Testing

```bash
python tools/loadtest.py --url http://localhost:8080/api/seats --rps 500 --seconds 10
```

An initial gateway benchmark using mock backends recorded:

| Metric | Result |
|---|---:|
| Target request rate | 500 requests/sec |
| Test duration | 10 seconds |
| Errors | 0 |
| p50 latency | 1.1 ms |
| p95 latency | 1.5 ms |

These are gateway benchmark results from a controlled 2-core sandbox with mock backends, not end-to-end production performance measurements.

## 🔄 Fault Tolerance

One of SeatSurge's important design considerations is backend failure during active ticket sales.

When a backend instance becomes unavailable:

1. The gateway detects the failed connection.
2. The unhealthy instance is temporarily removed from request distribution.
3. Requests are redirected to another healthy instance where retrying is safe.
4. Health checks periodically monitor the failed instance.
5. Once recovered, the instance automatically rejoins the load-balancing pool.

This helps maintain service availability even when individual backend instances fail.

## 🔮 Future Improvements

- Advanced bot detection and prevention.
- Enhanced payment gateway integration.
- Distributed waiting-room and queue management.
- Advanced traffic analytics and monitoring.
- Horizontal backend scaling.
- Improved observability and performance monitoring.

## 👥 Team

**Project:** SeatSurge  
**Domain:** Distributed Systems | Backend Engineering | High-Concurrency Applications

## 📜 License

This project is developed for educational and hackathon purposes.

---

**SeatSurge – Built to handle the rush, without losing the seats.**
