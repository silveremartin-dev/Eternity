# Eternity II Distributed Engine

**Authors:** Silvère Martin-Michiellot & Antigravity (Google DeepMind)  
**Version:** 4.0  
**Runtime:** Java 25 (`--enable-preview`) | Maven 3.9+  
**License:** MIT

---

## Overview

A high-performance distributed solver and interactive workbench dedicated to tackling the **Eternity II** edge-matching combinatorial puzzle ($16 \times 16$ board, 256 square pieces, $256! \times 4^{256} \approx 1.1 \times 10^{661}$ configurations). Built on modern **Java 25** with preview features and Virtual Threads, the engine combines zero-allocation 64-bit scalar bit-packing, iterative backtracking, stochastic refinement, optional TornadoVM GPU offloading, and a multi-protocol distributed client-server architecture (TCP, WebSockets, gRPC + FlatBuffers, and Prometheus observability).

---

## Screenshots

### Server Dashboard (`ServerApp`)
Live cluster orchestration, connected client & throughput charts, real-time log stream, and best-board visualization.

![Server Dashboard](docs/screenshots/server-dashboard.png)

### Distributed Solver Client (`ClientApp`)
Worker node dashboard with real-time throughput/score progression charts, optional TornadoVM GPU toggle, and live board rendering.

![Solver Client](docs/screenshots/client-solver.png)

### Puzzle Designer (`PuzzleDesigner`)
Interactive board and motif designer accessible from the Server Dashboard (**Tools → Puzzle Designer**), featuring random puzzle generation, color/pattern palette, and piece library inspection.

![Puzzle Designer](docs/screenshots/puzzle-designer.png)

### Puzzle Editor (`PuzzleEditor`)
Standalone dark-themed JavaFX editor for creating custom boards, designing individual tiles, loading the official 256-piece Eternity II set, and validating board constraints.

![Puzzle Editor](docs/screenshots/puzzle-editor.png)

### Web Telemetry Dashboard (`src/main/web-client`)
Responsive dark-mode web client connecting via WebSocket (`ws://localhost:12346`) and `/health` probes, with interactive solver visualization and standalone demo mode.

![Web Client](docs/screenshots/web-client.png)

---

## Core Features

- **⚡ Zero-Allocation Primitive Core:** 64-bit scalar tile encoding (`PiecePrimitive`: 10-bit ID, four 8-bit edge patterns, 2-bit rotation, 2-bit type, 1-bit placed flag) and flat 1D `BoardPrimitive` arrays enabling $O(1)$ bit-shift rotations and zero-heap inner search loops.
- **🧠 Multi-Strategy Solver Engine:**
  - **Iterative Backtracking (`EternitySolverEngine`):** Row-scan with `NeighborIndex` $O(1)$ lookup, locked hint tiles (`isFixed[]`), cancellation support, and batched telemetry.
  - **Hybrid Solver (`HybridSolver`):** Combines deterministic backtracking with **Stochastic Refinement (`StochasticRefinement`)** hill climbing (tile swaps & rotations respecting fixed hints).
  - **GPU Acceleration (`GPUEternitySolver` / `TornadoEternityDriver`):** Parallel bitwise candidate evaluation via TornadoVM (`@Parallel` OpenCL/PTX kernels) with automatic CPU fallback.
  - **Additional Strategies:** Standalone `BasicEternitySolver`, `RarePatternSolver`, and `MCTSSolver` (UCT search).
- **🌐 Distributed Client-Server Architecture:**
  - **TCP Cluster Channel (`12345`):** Virtual-thread-per-connection server with strict `ObjectInputFilter` allowlist + depth/reference/array/byte bounds and mandatory authentication.
  - **WebSocket Gateway (`12346`):** Real-time telemetry (`SERVER_STATS`), Origin header validation, and JWT/credential authentication.
  - **gRPC + FlatBuffers (`12347`):** Zero-copy binary serialization (`FlatBuffersSerializer`) with strict board dimension validation and rotation preservation.
  - **Prometheus & Health Probes (`12348`):** Native `/metrics`, `/health`, and `/ready` HTTP endpoints backed by Micrometer.
- **🛡️ Enterprise Security & Persistence:**
  - Exact-class `ObjectInputFilter` anti-RCE allowlist with resource limits on TCP streams.
  - Server-side board validation (`isValid()` and dimension verification) before updating the cluster master board.
  - BCrypt password hashing (`at.favre.lib:bcrypt`), HS256 JWT authentication (`JwtProvider` + `AuthInterceptor`), canonical path confinement in `PuzzleLoaderWriter`, and XSS-safe DOM rendering in the Web Client.
  - Crash-safe atomic JSON checkpointing (`StandardCopyOption.ATOMIC_MOVE`), optional Redis (`ConstraintCache` / `RedisJobQueue`), and PostgreSQL + HikariCP + Flyway schema migrations (`V1__init_schema.sql`).
- **🎨 Interactive Desktop & Web Interfaces:** JavaFX 19 Server Dashboard, Solver Client, Puzzle Designer, Puzzle Editor, plus a responsive HTML5/CSS3/JS Web Client.

---

## Performance Benchmarks

| Board Size | Piece Count | Time to First Solution | Strategy |
| :--- | :--- | :--- | :--- |
| **4×4** | 16 pieces | `< 10 ms` | Scanline / Basic Backtracking |
| **6×6** | 36 pieces | `< 50 ms` | Scanline Backtracking |
| **12×6** | 72 pieces | `~ 3.7 s` | Scanline Backtracking |
| **16×16** | 256 pieces | *Distributed / In progress* | Distributed Cluster (Hybrid + GPU) |

- **Candidate Throughput:** ~21 Million candidate evaluations per second per CPU core (`SimpleBenchmark`).
- **Automated Test Suite:** 91 JUnit 5 tests (90 passing, 1 `@Disabled` Docker-only integration class).

---

## Quick Start

### 1. Prerequisites
- **Java 25+** (with `--enable-preview`)
- **Maven 3.9+**
- **Docker** *(optional, for Redis and PostgreSQL)*

### 2. Build & Test
```bash
# Compile and package
mvn clean package -DskipTests

# Run the automated test suite
mvn test
```

### 3. Run the Server Dashboard
```bash
# Linux / macOS
MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.server.EternityServer"

# Windows (PowerShell)
$env:MAVEN_OPTS="--enable-preview"; mvn compile exec:java "-Dexec.mainClass=org.game.eternity2.server.EternityServer"
```

### 4. Run Solver Client(s)
```bash
# Linux / macOS
MAVEN_OPTS="--enable-preview" mvn compile exec:java -Dexec.mainClass="org.game.eternity2.client.EternityClient"

# Windows (PowerShell)
$env:MAVEN_OPTS="--enable-preview"; mvn compile exec:java "-Dexec.mainClass=org.game.eternity2.client.EternityClient"
```

*(You can also use `launch_system.bat` on Windows or `./launch_system.sh` on Linux/macOS to start the server and clients together.)*

### 5. Access Endpoints
- **TCP Solver:** `localhost:12345`
- **WebSocket Gateway:** `ws://localhost:12346`
- **gRPC Service:** `localhost:12347`
- **Prometheus Metrics:** `http://localhost:12348/metrics`
- **Health / Readiness:** `http://localhost:12348/health` & `http://localhost:12348/ready`
- **Web Dashboard:** Open `src/main/web-client/index.html` in your browser (or serve with `java -m jdk.httpserver -p 8080 -d src/main/web-client`).

---

## Tech Stack & Architecture

| Layer | Technology | Status |
| :--- | :--- | :--- |
| **Runtime** | Java 25 (`--enable-preview`) | ✅ Active |
| **Concurrency** | Virtual Threads (`Thread.ofVirtual`), Scheduled Pools | ✅ Active |
| **Zero-Copy Serialization** | Google FlatBuffers 23.5.26 | ✅ Active |
| **RPC & Networking** | TCP Sockets, WebSockets 1.5.3, gRPC 1.60.0 + Protobuf 3.24 | ✅ Active |
| **GPU Acceleration** | TornadoVM 4.0.0-jdk25 (OpenCL / PTX) | ✅ Active (with automatic CPU fallback) |
| **Caching & Queues** | In-Memory Queue (default) + Redis (Lettuce async) | ✅ Active |
| **Persistence** | Atomic JSON Checkpoints + PostgreSQL / HikariCP / Flyway | ✅ Active |
| **Security** | Strict `ObjectInputFilter`, BCrypt, JJWT 0.12.3, Origin checks | ✅ Active |
| **Metrics & Logs** | Micrometer, Prometheus, Log4j2 async | ✅ Active |
| **Testing** | JUnit 5, Mockito, TestFX, gRPC Testing, Testcontainers | ✅ 90 passing (1 Docker-only skipped) |

---

## Project Structure

```text
eternity/
├── src/main/java/org/game/eternity2/
│   ├── client/          # JavaFX ClientApp, EternityClient, JobExecutor, ClientStatistics, gRPC client
│   ├── config/          # ConfigurationManager (persistent key-value store)
│   ├── editor/          # PuzzleEditor standalone JavaFX GUI
│   ├── i18n/            # I18nProvider & ResourceBundles (en, fr, de, es)
│   ├── io/              # FlatBuffersSerializer, JsonSolutionPersistence, PuzzleLoaderWriter
│   ├── kernel/          # TornadoVM GPU compute kernels (EternityKernel) & TornadoEternityDriver
│   ├── model/           # BoardPrimitive, PiecePrimitive (64-bit), Hint, UnifiedPuzzle
│   ├── server/          # ServerApp, EternityServer, PuzzleDesigner, JobManager, EternityWebSocketServer
│   │   ├── benchmark/   # JMH (KernelBenchmark) & SimpleBenchmark suites
│   │   ├── db/          # DatabaseManager, HikariCP, ConfigDAO, Flyway migrations
│   │   ├── grpc/        # EternityServiceImpl (gRPC endpoint)
│   │   ├── monitoring/  # MetricsProvider & MetricsServer (Prometheus / Micrometer)
│   │   ├── redis/       # RedisConnectionManager, RedisJobQueue, ConstraintCache, JobManagerFactory
│   │   ├── security/    # JwtProvider, AuthInterceptor, PasswordUtils
│   │   └── strategy/    # BorderFirstStrategy, ScanlineStrategy
│   ├── solver/          # EternitySolverEngine, HybridSolver, StochasticRefinement, GPUEternitySolver, MCTSSolver, etc.
│   ├── ui/              # Shared UI components
│   └── util/            # BoardRenderer and utility helpers
├── src/main/resources/  # Bundled puzzles (.json), i18n bundles, db/migration/V1__init_schema.sql, log4j2.xml, schema
├── src/main/web-client/ # HTML5 / CSS3 / Vanilla JS Web Dashboard
├── docs/                # Architecture, setup guides, benchmarks, and UI screenshots
├── k8s/                 # Kubernetes deployment manifests & HPA
├── scripts/             # Local/K8s/cloud deployment & healthcheck scripts
├── Dockerfile           # Multi-stage Java 25 container build
└── docker-compose.yml   # Local Redis, Redis Commander & PostgreSQL stack
```

---

## Documentation Index

- [System Architecture](docs/ARCHITECTURE.md)
- [Quick Start Guide](docs/QUICKSTART.md)
- [Deployment Guide (Local, Docker & Kubernetes)](docs/DEPLOYMENT.md)
- [Benchmarking Guide](docs/BENCHMARKING.md)
- [Eternity II Game Rules & Mathematical Background](docs/ETERNITY2_GAME.md)
- [Redis Setup & Clustering](docs/REDIS_SETUP.md)
- [TLS & Security Configuration](docs/TLS_SETUP.md)
- [TornadoVM GPU Acceleration Setup](docs/TORNADOVM_SETUP.md)
- [Intel GPU OpenCL Diagnostics](docs/INTEL_GPU_OPENCL.md)

---

© 2026 Silvère Martin-Michiellot & Antigravity
