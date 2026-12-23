# Build stage
FROM maven:3.9.9-eclipse-temurin-25 AS build
WORKDIR /app

# Install dependencies for downloading flatc
RUN apt-get update && apt-get install -y wget unzip && rm -rf /var/lib/apt/lists/*

# Download FlatBuffers compiler (flatc) for Linux
# Using version 23.5.26 to match pom.xml
RUN wget https://github.com/google/flatbuffers/releases/download/v23.5.26/Linux.flatc.binary.clang++-12.zip -O flatc.zip && \
    unzip flatc.zip -d /usr/local/bin && \
    chmod +x /usr/local/bin/flatc && \
    rm flatc.zip

COPY pom.xml .
COPY src ./src
COPY tools ./tools

# Run Maven build and copy runtime dependencies
RUN mvn clean package dependency:copy-dependencies -DskipTests -Dflatc.executable=/usr/local/bin/flatc

# Runtime stage
FROM eclipse-temurin:25-jre-noble
WORKDIR /app

# Create a non-root user for security
RUN groupadd -r eternity && useradd -r -g eternity eternity

# Copy the built artifact and runtime dependencies
COPY --from=build /app/target/eternity-1.0-SNAPSHOT.jar /app/app.jar
COPY --from=build /app/target/dependency /app/libs

# Expose EternityServer ports (TCP, WebSocket, gRPC, Prometheus/Health)
EXPOSE 12345 12346 12347 12348

# Set ownership
RUN chown -R eternity:eternity /app

USER eternity

# Environment variables
ENV REDIS_HOST=localhost
ENV REDIS_PORT=6379

ENTRYPOINT ["java", "--enable-preview", "-cp", "/app/app.jar:/app/libs/*", "org.game.eternity2.server.EternityServer"]
