FROM gradle:7.6.4-jdk11 AS build
WORKDIR /workspace
COPY build.gradle settings.gradle ./
COPY src ./src
RUN gradle bootJar --no-daemon -x test

FROM eclipse-temurin:11-jre-alpine
WORKDIR /app
RUN apk add --no-cache tzdata fontconfig ttf-dejavu
ENV TZ=Asia/Seoul
COPY --from=build /workspace/build/libs/*.jar /app/app.jar
EXPOSE 18095
ENTRYPOINT ["java", "-Xms128m", "-Xmx384m", "-jar", "/app/app.jar"]
