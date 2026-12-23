# Eternity II - System Architecture

**Authors:** Silvère Martin-Michiellot, Antigravity (Google DeepMind)  
**Version:** 4.0 - High Performance Cloud-Native & GPU-Accelerated  
**Stack:** Java 25 (`--enable-preview`) + Virtual Threads + gRPC + FlatBuffers + TornadoVM GPU + Kubernetes

---

## 1. Executive Summary

Eternity II is a high-performance distributed solver designed to tackle large-scale edge-matching combinatorics ($16 \times 16$ board with $256$ pieces). The system combines low-level bitwise primitive acceleration, multi-paradigm solving algorithms (MCV Backtracking, MCTS, Stochastic Simulated Annealing, GPU Offloading), zero-copy binary network serialization, and distributed job orchestration.

---

## 2. High-Level Architecture Diagram

```mermaid
graph TB
    subgraph Clients ["Client Tier"]
        WebClient["Web Dashboard<br/>HTML5 / CSS / WebSocket"]
        JavaClient["Java Solver Node<br/>JavaFX + Sockets + gRPC"]
        WorkerNode["Headless Worker<br/>CLI / GPU Acceleration"]
    end

    subgraph LoadBalancer ["Ingress / Load Balancer"]
        Ingress["Kubernetes Ingress / Gateway<br/>Port Routing"]
    end

    subgraph ServerCluster ["Server & Orchestration Tier"]
        ServerCore["EternityServer<br/>Master Node & Synchronization"]
        WSServer["WebSocket Server (12346)<br/>Live Cluster Telemetry"]
        GRPCServer["gRPC Service (12347)<br/>FlatBuffers Zero-Copy"]
        MetricsServer["Prometheus Exporter (12348)<br/>/metrics, /health, /ready"]
        JobMgr["JobManager & Queue<br/>Work Stealing Dispatcher"]
    end

    subgraph SolversTier ["Solver Engine Tier"]
        Engine["EternitySolverEngine<br/>Iterative MCV Backtracking"]
        MCTS["MCTSSolver<br/>UCT Arborescence Search"]
        Stoch["StochasticRefinement<br/>Simulated Annealing"]
        GPU["GPUEternitySolver<br/>TornadoVM OpenCL/PTX Kernels"]
    end

    subgraph DataStorage ["Data & Cache Tier"]
        RedisQueue[("Redis Cluster<br/>LPUSH / BRPOP Queues")]
        RedisCache[("Redis ConstraintCache<br/>Pruning State Cache")]
        Postgres[("PostgreSQL DB<br/>HikariCP + Flyway")]
        AtomicJSON[("Atomic Storage<br/>Crash-Safe Solutions JSON")]
    end

    Clients --> Ingress
    Ingress --> ServerCore
    ServerCore --> WSServer
    ServerCore --> GRPCServer
    ServerCore --> MetricsServer
    ServerCore --> JobMgr

    JobMgr --> SolversTier
    JobMgr <--> RedisQueue
    SolversTier <--> RedisCache
    ServerCore --> Postgres
    ServerCore --> AtomicJSON
```

---

## 3. Technology Stack & Component Details

### 3.1 Zero-Allocation Domain Model (`org.game.eternity2.model`)
- **`PiecePrimitive`:** 64-bit packed scalar (`long`) containing:
  - `ID`: 10 bits (bits 0–9, values 0 to 1,023)
  - `Top Edge`: 8 bits (bits 10–17, values 0 to 255)
  - `Right Edge`: 8 bits (bits 18–25, values 0 to 255)
  - `Bottom Edge`: 8 bits (bits 26–33, values 0 to 255)
  - `Left Edge`: 8 bits (bits 34–41, values 0 to 255)
  - `Rotation`: 2 bits (bits 42–43, values 0 to 3)
  - `Piece Type`: 2 bits (bits 44–45: `0` = corner, `1` = edge, `2` = inner)
  - `Placed Flag`: 1 bit (bit 46)
- **`BoardPrimitive`:** Flat 1D `long[]` board representation with bounds-checked placement, instant boundary constraint evaluation, and edge-match scoring without intermediate object allocations.

### 3.2 Solving Strategies (`org.game.eternity2.solver`)
1. **Iterative MCV Backtracking (`EternitySolverEngine`):**
   - Row-scanning with Most Constrained Variable heuristic.
   - Bit-vector lookups with `NeighborIndex` and `GlobalPruner`.
   - Immutable hint tile enforcement via `boolean[] isFixed`.
2. **Monte Carlo Tree Search (`MCTSSolver`):**
   - Upper Confidence Bound for Trees: $UCT = \frac{W_i}{N_i} + c \sqrt{\frac{\ln N_p}{N_i}}$ with $c = \sqrt{2}$.
   - Stochastic rollout on remaining tile pools with terminal dead-end detection.
3. **GPU Hardware Offloading (`GPUEternitySolver` & `TornadoEternityDriver`):**
   - TornadoVM OpenCL/PTX kernels compiling candidate validation directly to parallel compute units.
4. **Stochastic Refinement (`StochasticRefinement`):**
   - Simulated annealing escaping local maxima via 1-tile rotations and 2-tile swaps.

### 3.3 Zero-Copy Network & Distributed Queues (`org.game.eternity2.io`, `server.grpc`)
- **gRPC + FlatBuffers:** High-throughput binary serialization of board states (`FlatBuffersSerializer`) with strict dimension validation (`1..64`) and rotation preservation.
- **WebSocket Gateway (`EternityWebSocketServer`):** Real-time telemetry (`SERVER_STATS`) for the Web Dashboard with Origin validation and JWT/credential authentication.
- **Job Queues & Cache:** Thread-safe `InMemoryJobQueue` by default, with optional Redis (`RedisJobQueue` + `ConstraintCache`) via Lettuce async client and PostgreSQL schema migrations (`src/main/resources/db/migration/V1__init_schema.sql`) via HikariCP + Flyway.

### 3.4 Security & Hardening (`org.game.eternity2.server.security`)
- **Anti-RCE Socket Filter:** Strict `ObjectInputFilter` exact-class allowlist with `maxdepth`, `maxrefs`, `maxarray`, and `maxbytes` limits on TCP sockets, plus mandatory authentication before job/result commands and server-side board validation.
- **BCrypt Password Hashing:** Salted hashing with `at.favre.lib:bcrypt`.
- **JWT Authentication:** 256-bit HS256 tokens validated in `AuthInterceptor` (gRPC) and `EternityWebSocketServer` (WebSocket), with in-memory cryptographically random key fallback when `JWT_SECRET` is unset.
- **Path Traversal & XSS Protection:** Canonical path confinement in `PuzzleLoaderWriter` and safe DOM text insertion in the Web Client.
- **Atomic File Persistence:** Crash-resilient checkpoint and user database writes using temporary `.tmp` files and `StandardCopyOption.ATOMIC_MOVE`.

---

## 4. Port Allocations (Default Base Port: 12345)

| Port | Protocol | Purpose |
| :--- | :--- | :--- |
| `12345` | TCP (Custom Sockets) | Native cluster solving channel with `ObjectInputFilter` |
| `12346` | WebSocket (`ws://`) | Real-time web client telemetry and board rendering |
| `12347` | gRPC (`HTTP/2`) | High-performance RPC with FlatBuffers serialization |
| `12348` | HTTP | Prometheus metrics (`/metrics`), health (`/health`), readiness (`/ready`) |

---

© 2026 Silvère Martin-Michiellot & Antigravity
