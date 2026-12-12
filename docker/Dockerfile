# 多阶段构建：Maven 打包 → JRE + python3(pdfplumber) 运行
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# 先只拷 pom，利用层缓存
COPY pom.xml .
RUN mvn -q -B -DskipTests dependency:go-offline || true
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy
ENV TZ=Asia/Shanghai
# pdfplumber 用于表格旁路抽取（PRD F2 表格单独成块）
RUN apt-get update \
 && apt-get install -y --no-install-recommends python3 python3-pip \
 && rm -rf /var/lib/apt/lists/* \
 && python3 -m pip install --no-cache-dir --quiet pdfplumber==0.11.8

WORKDIR /app
COPY --from=build /build/target/*.jar /app/app.jar
COPY scripts /app/scripts
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/app.jar"]
