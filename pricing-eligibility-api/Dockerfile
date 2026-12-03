FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace/pricing-eligibility-api
COPY pricing-eligibility-api/pom.xml .
COPY pricing-eligibility-api/src src
COPY docs/openapi/pricing-eligibility-api.yaml /workspace/docs/openapi/pricing-eligibility-api.yaml
RUN mvn -q -DskipTests package

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/pricing-eligibility-api/target/pricing-eligibility-api-1.0.0.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
