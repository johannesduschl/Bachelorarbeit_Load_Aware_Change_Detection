FROM gradle:9.2.1-jdk25-ubi AS build

WORKDIR /app

COPY . .

RUN gradle :receiver:installDist --no-daemon

FROM eclipse-temurin:25-jre

WORKDIR /app

COPY --from=build /app/receiver/build/install/receiver ./

CMD ["bin/receiver"]