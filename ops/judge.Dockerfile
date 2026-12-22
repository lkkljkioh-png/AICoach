FROM python:3.12-alpine3.24 AS python
RUN apk upgrade --no-cache
USER 65534:65534

FROM eclipse-temurin:21-jdk-alpine AS java
RUN apk upgrade --no-cache
USER 65534:65534

FROM node:22-alpine AS js
FROM alpine:3.24 AS node
RUN apk upgrade --no-cache && apk add --no-cache libstdc++
COPY --from=js /usr/local/bin/node /usr/local/bin/node
USER 65534:65534

FROM debian:trixie-slim AS gcc
RUN apt-get update && apt-get -y upgrade && apt-get install -y --no-install-recommends g++ libc6-dev && gcc -dumpversion | grep -x 14
USER 65534:65534
