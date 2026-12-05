FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace/delivery-order-api
COPY delivery-order-api/pom.xml .
COPY delivery-order-api/src src
COPY docs/openapi/delivery-order-api.yaml /workspace/docs/openapi/delivery-order-api.yaml
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/delivery-order-api/target/delivery-order-api-1.0.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]

