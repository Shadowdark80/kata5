#!/usr/bin/env bash
set -e
docker compose up -d --wait
java -jar ../fibonacci-service/target/fibonacci-service-1.0.jar f1 localhost 8081 http://localhost:8500 &
java -jar ../fibonacci-service/target/fibonacci-service-1.0.jar f2 localhost 8082 http://localhost:8500 &
java -jar ../fibonacci-service/target/fibonacci-service-1.0.jar f3 localhost 8083 http://localhost:8500 &
java -jar ../prime-service/target/prime-service-1.0.jar prime-a localhost 8084 http://localhost:8500 &
java -jar ../prime-service/target/prime-service-1.0.jar prime-b localhost 8085 http://localhost:8500 &
java -jar ../prime-service/target/prime-service-1.0.jar prime-c localhost 8086 http://localhost:8500 &
wait
