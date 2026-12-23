# Eternity II - Quick Start Guide

**Authors:** Silvère Martin-Michiellot, Antigravity (Google DeepMind)

---

## 🚀 Get Started in Under 3 Minutes

### Prerequisites

- ✅ **Java 25+** installed (with `--enable-preview`)
- ✅ **Maven 3.9+** installed
- ✅ **Docker** installed (optional, for Redis and PostgreSQL)

---

### Step 1: Build the Project

```bash
mvn clean package -DskipTests
```

---

### Step 2: Choose Your Execution Mode

#### Mode A: Standalone In-Memory (No Redis Required)

1. **Start the Master Server:**
   ```bash
   # Linux / macOS
   MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.server.EternityServer"

   # Windows (PowerShell)
   $env:MAVEN_OPTS="--enable-preview"; mvn compile exec:java "-Dexec.mainClass=org.game.eternity2.server.EternityServer"
   ```
   *(Or run `launch_system.bat` on Windows / `./launch_system.sh` on Linux/macOS to launch the server and clients together.)*
2. In the Server UI, select a puzzle (e.g., `puzzle_16x16_empty_board`, `puzzle_4x4_empty_board`, or `puzzle_6x6_empty_board`) and click **Start Server**.
3. **Start One or More Client Solvers:**
   ```bash
   # Linux / macOS
   MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.client.ClientApp"

   # Windows (PowerShell)
   $env:MAVEN_OPTS="--enable-preview"; mvn compile exec:java "-Dexec.mainClass=org.game.eternity2.client.EternityClient"
   ```
4. Click **Connect** in the Client UI to begin distributed computation.

---

#### Mode B: Distributed with Redis & Database

1. **Start Infrastructure Services:**
   ```bash
   docker-compose up -d
   ```
2. **Verify Redis is Running:**
   ```bash
   docker exec -it eternity-redis redis-cli PING
   # Output should be: PONG
   ```
3. **Launch Server and Clients:**
   ```bash
   # Server
   MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.server.EternityServer"

   # Client
   MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.client.EternityClient"
   ```

---

#### Mode C: Kubernetes Cluster (Local / Minikube / Docker Desktop)

```bash
# 1. Build Docker Image
docker build -t eternity-server:latest .

# 2. Apply Kubernetes Manifests
kubectl apply -f k8s/redis.yaml
kubectl apply -f k8s/eternity.yaml
kubectl apply -f k8s/hpa.yaml

# 3. Check Pod Status
kubectl get pods

# 4. Port-Forward to the Server
kubectl port-forward svc/eternity-server 12345:12345 12346:12346 12347:12347 12348:12348
```

---

## 🧪 Verifying the Deployment

### Test 1: Health & Readiness Endpoints
```bash
curl http://localhost:12348/health
# Response: {"status":"UP"}

curl http://localhost:12348/ready
# Response: {"status":"READY"}
```

### Test 2: Prometheus Metrics Scrape
```bash
curl http://localhost:12348/metrics
# Prometheus text format containing eternity_active_clients, eternity_jobs_completed_total, eternity_pieces_placed_total, etc.
```

### Test 3: Web Dashboard
Open `src/main/web-client/index.html` in any modern web browser (or serve via `python -m http.server 8080 --directory src/main/web-client`) to connect over WebSocket (`ws://localhost:12346`) and monitor live telemetry, or test in standalone demo mode when the server is offline.

---

## 🔧 Key Environment Variables

| Variable | Default Value | Description |
| :--- | :--- | :--- |
| `REDIS_HOST` | `localhost` | Redis server hostname |
| `REDIS_PORT` | `6379` | Redis server port |
| `DB_ENABLED` | `true` | Enable/disable PostgreSQL persistence |
| `DB_URL` | `jdbc:postgresql://localhost:5432/eternity` | PostgreSQL JDBC connection URL |
| `DB_USER` | `postgres` | Database username |
| `DB_PASSWORD` | `postgres` | Database password |
| `AUTH_ENABLED` | `true` | Enable/disable gRPC JWT authentication |
| `JWT_SECRET` | *(Random 256-bit)* | Secret key for signing JWT tokens (min 32 bytes) |
| `JWT_VALIDITY_HOURS` | `24` | JWT token validity duration in hours |
| `WS_ALLOWED_ORIGINS` | *(localhost / file)* | Comma-separated allowed `Origin` headers for WebSocket |
| `ETERNITY_LANG` | `en` | Default UI language (`en`, `fr`, `de`, `es`) |

---

© 2026 Silvère Martin-Michiellot & Antigravity
