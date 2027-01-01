# Kata 5 – Dynamic load balancing with NGINX and Consul

## 1. Goal

This kata uses **NGINX** as the single entry point to two groups of replicas. Each public route goes to its own `upstream`, and **Consul** registers the replicas, checks their health and lets NGINX discover them.

The main learning goals are:

- Distinguish **routing by path** (which group answers) from **load balancing** (which replica of the group answers).
- Discover the replicas of each service with Consul **DNS SRV** records.
- Stop and add replicas while the clients keep using the same URLs, without editing the configuration or reloading NGINX.

The domain is simple: one service returns the first `n` **Fibonacci** numbers and the other returns the first `n` **prime** numbers.

> `fibonacci-service`, `fibonacci-client` and the base load balancer files were provided by the professor. The work of this kata is `prime-service`, `prime-client` and the second upstream.

## 2. Requirements and dependencies

| Item | Version | Purpose |
|---|---|---|
| JDK | 25 | Compile and run |
| Maven | 3.x | Build tool |
| Docker Desktop | With Docker Compose | Run NGINX and Consul |
| NGINX | `nginx:stable` (1.30.9 when verified) | Entry point. Version 1.27.3 or later is required by `resolve` |
| Consul | `hashicorp/consul:2.1.0` | Registry, health checks and DNS |
| `io.javalin:javalin` | 7.2.4 | HTTP server of the services |
| `com.google.code.gson:gson` | 2.14.0 | JSON conversion |
| `org.junit.jupiter:junit-jupiter` | 5.12.2 | Automated tests (`test` scope) |

## 3. Topology

```mermaid
flowchart LR
    FC[fibonacci-client] --> N
    PC[prime-client] --> N
    subgraph Docker
        N["NGINX :8080"]
        C["Consul :8500 (HTTP), :8600 (DNS)"]
    end
    N -- "/api/v1/fibonacci/" --> F["f1 :8081<br>f2 :8082<br>f3 :8083"]
    N -- "/api/v1/primes/" --> P["p1 :8091<br>p2 :8092<br>p3 :8093"]
    N -. "DNS SRV" .-> C
    C -. "GET /health every 5 s" .-> F
    C -. "GET /health every 5 s" .-> P
```

NGINX and Consul run in containers that share the network created by Docker Compose. The replicas are Java processes that run **on the host**, so they are registered in Consul as `host.docker.internal`, an address that the containers can reach.

| Public route | Upstream | Name in Consul | Replicas and ports |
|---|---|---|---|
| `GET /api/v1/fibonacci/?n=` | `fibonacci_1` | `fibonacci_service_v1` | `f1` 8081 · `f2` 8082 · `f3` 8083 |
| `GET /api/v1/primes/?n=` | `primes_1` | `prime_service_v1` | `p1` 8091 · `p2` 8092 · `p3` 8093 |

| Port | Component |
|---|---|
| 8080 | NGINX, the public entry point |
| 8500 | Consul API and web interface (<http://localhost:8500/ui>) |
| 8600 | Consul DNS, only reachable inside the Docker network |

## 4. How to build and run

### Build

```bash
git clone https://github.com/Shadowdark80/kata5.git
cd kata5
mvn -f fibonacci-service/pom.xml clean package
mvn -f fibonacci-client/pom.xml clean package
mvn -f prime-service/pom.xml clean package      # also runs the 6 tests
mvn -f prime-client/pom.xml clean package
```

### Start NGINX and Consul

With Docker Desktop running:

```bash
cd load-balancer
docker compose up -d --wait
cd ..
```

### Start the replicas

Run each command in its own terminal, from the root of the project. The arguments are the replica identifier, the host, the port and the Consul address.

```bash
java -jar fibonacci-service/target/fibonacci-service-1.0.jar f1 localhost 8081 http://localhost:8500
java -jar fibonacci-service/target/fibonacci-service-1.0.jar f2 localhost 8082 http://localhost:8500
java -jar fibonacci-service/target/fibonacci-service-1.0.jar f3 localhost 8083 http://localhost:8500

java -jar prime-service/target/prime-service-1.0.jar p1 localhost 8091 http://localhost:8500
java -jar prime-service/target/prime-service-1.0.jar p2 localhost 8092 http://localhost:8500
java -jar prime-service/target/prime-service-1.0.jar p3 localhost 8093 http://localhost:8500
```

Each replica prints `Registered : p1 as host.docker.internal:8091` when Consul accepts it.

On macOS, `./start.sh` inside `load-balancer` starts the containers and the six replicas at once. On Windows, use the commands above.

### Start the clients

Each client sends requests continuously to its public route and prints which replica answered:

```bash
java -jar fibonacci-client/target/fibonacci-client-1.0.jar
java -jar prime-client/target/prime-client-1.0.jar
```

### Stop everything

Press `Ctrl+C` in the terminals and run `docker compose down` inside `load-balancer`.

## 5. Project structure and main classes

```
kata5
├── fibonacci-service, fibonacci-client     # Provided by the professor, not modified
├── prime-service
│   ├── src/main/java/kata5/Main.java       # Reads the arguments and starts the replica
│   ├── src/main/java/kata5/WebService.java # HTTP routes, prime numbers and registration in Consul
│   └── src/test/java/kata5/WebServiceTest.java
├── prime-client
│   └── src/main/java/kata5/Main.java       # Requests /api/v1/primes/ and prints the X-Node header
├── load-balancer
│   ├── compose.yaml                        # NGINX and Consul containers
│   ├── webservice.conf                     # Upstreams and public routes
│   ├── start.sh                            # Starts the containers and the six replicas
│   └── check                               # Consul URLs to see the health of each service
└── docs/images                             # Screenshots used in this README
```

**Contract of `prime-service`:**

| Route | Response |
|---|---|
| `GET /?n=5` | `200` + `[2,3,5,7,11]`, with the replica identifier in the `X-Node` header |
| `GET /?n=0` | `200` + `[]` |
| `GET /` without `n`, or with a negative or non-integer `n` | `400` + `n must be an integer zero or greater` |
| `GET /health` | `200` + `OK` |

## 6. How the dynamic discovery works

Each group has its own `upstream` in `webservice.conf`:

```nginx
upstream primes_1 {
    zone primes_1 64k;
    resolver consul:8600 valid=5s;
    server service.consul service=prime_service_v1 resolve;
}

location /api/v1/primes/ {
    proxy_pass http://primes_1/;
}
```

1. When a replica starts, it registers itself in Consul with a unique `ID`, the shared service `Name`, its address, its port and an HTTP check on `/health`.
2. Consul calls `/health` every 5 seconds. Its DNS only returns the replicas that are healthy.
3. NGINX asks Consul for the SRV records, which contain the **address and port** of each replica, and keeps the answer for 5 seconds (`valid=5s`).
4. `resolve` updates the list of servers, stored in the shared memory `zone`, without reloading NGINX.

For this reason, a change is not immediate: it takes up to about 10 seconds (health check interval plus DNS cache), and a little more if the health check has to time out.

**More than three replicas.** By default, Consul returns at most three replicas in each DNS answer over UDP, chosen at random. With four healthy replicas, NGINX uses three of them at a time and the group changes when the DNS answer is renewed, so all four receive requests over time.

## 7. How to check distribution, removal and addition of replicas

**Distribution.** Start both clients. The `Node` value must alternate between the replicas of each group. A single request also works:

```bash
curl -i "http://localhost:8080/api/v1/primes/?n=10"      # On Windows PowerShell, use curl.exe
```

**Healthy replicas seen by NGINX**, from the `load-balancer` folder:

```bash
docker compose exec consul nslookup -port=8600 -type=srv prime_service_v1.service.consul 127.0.0.1
# prime_service_v1.service.consul  service = 1 1 8091 host.docker.internal
# prime_service_v1.service.consul  service = 1 1 8092 host.docker.internal
# prime_service_v1.service.consul  service = 1 1 8093 host.docker.internal
```

**Removal.** Press `Ctrl+C` in the terminal of `p1`. After a few seconds only `p2` and `p3` answer, and the Fibonacci route is not affected.

**Addition.** Start a new replica with NGINX running. After a few seconds it starts to receive requests:

```bash
java -jar prime-service/target/prime-service-1.0.jar p4 localhost 8094 http://localhost:8500
```

## 8. Verification

### Automated tests

`prime-service` has 6 tests (`mvn -f prime-service/pom.xml test`), and all of them pass. `WebServiceTest` starts the real service on a free port with a fake Consul server, so neither Docker nor Consul is needed. It checks:

- The first `n` primes and the boundary values `n=0` and `n=1`.
- The `400` response when `n` is missing, empty, negative or not an integer.
- The `X-Node` header and the `/health` route.
- The data sent to Consul, and that the service stops if Consul rejects the registration.

### Distribution, removal and addition

30 requests were sent to each public route in every step, and all of them returned `200`. NGINX was not restarted or reloaded at any moment. This check was run with Docker on Linux.

| Step | `/api/v1/fibonacci/` | `/api/v1/primes/` |
|---|---|---|
| 1. Six replicas running | `f1` 10 · `f2` 10 · `f3` 10 | `p1` 10 · `p2` 10 · `p3` 10 |
| 2. `p1` stopped | `f1` 10 · `f2` 10 · `f3` 10 | `p2` 15 · `p3` 15 |
| 3. New replica `p4` added | `f1` 10 · `f2` 10 · `f3` 10 | `p2` 10 · `p3` 10 · `p4` 10 |

The same query returned the same result from every replica: `?n=10` gives `[2,3,5,7,11,13,17,19,23,29]` in `p1`, `p2` and `p3`.

### Screenshots

These screenshots were taken on Windows with Docker Desktop.

**NGINX and Consul running in Docker Desktop**

![Load balancer containers running](docs/images/docker-compose.png)

**Each replica of `prime-service` registered in Consul**

![Replica p1 registered on port 8091](docs/images/replica-p1.png)

![Replica p2 registered on port 8092](docs/images/replica-p2.png)

![Replica p3 registered on port 8093](docs/images/replica-p3.png)

**`prime-client`: the requests are shared between `p1`, `p2` and `p3`**

![Client output alternating between the three replicas](docs/images/prime-client.png)

**Public route opened in the browser through NGINX**

![First 15 primes returned on port 8080](docs/images/browser.png)

**Addition: `p4` starts on port 8094 with NGINX running**

![Replica p4 registered on port 8094](docs/images/replica-p4.png)

`p4` starts to receive requests without reloading NGINX. There are now four healthy replicas, so the output also shows the limit of three replicas per DNS answer explained in section 6: first `p3`, `p1` and `p4` answer, and then `p2`, `p1` and `p4`.

![Client output with the new replica p4](docs/images/addition-p4.png)

**Removal: `p2` is stopped**

The route keeps working with the healthy replicas `p1`, `p3` and `p4`, and `p2` no longer receives requests.

![Client output without p2](docs/images/removal-p2.png)

## 9. Kata repetitions

The same deployment was repeated **three times**, with the same upstreams. Each repetition is in its own branch and starts from the files provided by the professor.

| Repetition | Branch | Small variation introduced |
|---|---|---|
| 1 | `develop1` | First version: replicas `p1`, `p2` and `p3` on ports 8084 to 8086 |
| 2 | `develop2` | New replica identifiers: `prime-a`, `prime-b` and `prime-c` |
| 3 | `develop3` | New replica ports: 8091 to 8093 |
| Final | `master` | Final, evaluable version: `develop3` plus the automated tests and this README |

## 10. Explanatory video

Video: **[link to the video](https://ADD-VIDEO-LINK-HERE)**
