FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
RUN sh mvnw -B -DskipTests package
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /build/target/hisabo-backend-*.jar /app/hisabo.jar
USER 10001:10001
ENV LEDGER_DATA_DIR=/tmp/hisabo-preview
ENTRYPOINT ["java","-jar","/app/hisabo.jar"]
