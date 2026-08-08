FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY services/studio-api/pom.xml services/studio-api/pom.xml
COPY packages/contracts/openapi packages/contracts/openapi
WORKDIR /workspace/services/studio-api
RUN mvn -q -B dependency:go-offline
COPY services/studio-api/src src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
# 健康检查依赖 curl;eclipse-temurin:21-jre 基础镜像默认不含 wget/curl
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY --from=build /workspace/services/studio-api/target/studio-api-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
