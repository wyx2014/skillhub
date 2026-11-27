# 技能站 Web 构建阶段
FROM node:20-alpine AS web-builder
WORKDIR /web
ARG VITE_API_GATEWAY_PREFIX=/tpcoworkapi
ENV VITE_API_GATEWAY_PREFIX=${VITE_API_GATEWAY_PREFIX}
COPY web/package*.json ./
RUN npm install --legacy-peer-deps
COPY web .
RUN npm run build

# Java 构建阶段
FROM maven:3.8-openjdk-8 AS builder
WORKDIR /build

# 配置阿里云Maven仓库加速依赖下载
RUN mkdir -p /root/.m2 && echo '<?xml version="1.0" encoding="UTF-8"?>\
<settings><mirrors><mirror>\
<id>aliyun</id>\
<mirrorOf>central</mirrorOf>\
<url>https://maven.aliyun.com/repository/public</url>\
</mirror></mirrors></settings>' > /root/.m2/settings.xml

COPY pom.xml .
RUN mvn dependency:go-offline -B
COPY src ./src
COPY --from=web-builder /web/dist ./src/main/resources/static
RUN mvn clean package -DskipTests -B

# 运行阶段
FROM eclipse-temurin:8-jre
LABEL maintainer="tpcoworkhub"
WORKDIR /app

COPY --from=builder /build/target/tpcoworkhub-1.0.0.jar app.jar

EXPOSE 8080

ENV JAVA_OPTS="-Xms256m -Xmx512m"
ENV DB_HOST=mysql
ENV DB_PORT=3306
ENV DB_USERNAME=root
ENV DB_PASSWORD=123456

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
