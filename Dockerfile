FROM node:22-alpine@sha256:83d923b3c7447fd998cbada9d918d67f64efc7375a104f4ce681f0e8cd496400 AS console
WORKDIR /build
COPY web/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-fund --no-audit
COPY web/tsconfig.json web/index.html web/vite.config.ts ./
COPY web/src ./src
RUN npm run build

FROM maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS service
WORKDIR /app
COPY pom.xml .
COPY src/main ./src/main
COPY --from=console /build/dist ./web/dist
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package && cp target/sahara-*.jar /sahara.jar

FROM eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89
WORKDIR /app
COPY --from=service /sahara.jar .
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-XX:+ExitOnOutOfMemoryError","-jar","sahara.jar"]
