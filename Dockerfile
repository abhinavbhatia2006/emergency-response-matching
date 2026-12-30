FROM node:22-alpine AS console
WORKDIR /build
COPY web/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-fund --no-audit
COPY web/tsconfig.json web/index.html web/vite.config.ts ./
COPY web/src ./src
RUN npm run build

FROM maven:3.9-eclipse-temurin-25 AS service
WORKDIR /app
COPY pom.xml .
COPY src/main ./src/main
COPY --from=console /build/dist ./web/dist
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package && cp target/relay-*.jar /relay.jar

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
COPY --from=service /relay.jar .
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-XX:+ExitOnOutOfMemoryError","-jar","relay.jar"]
