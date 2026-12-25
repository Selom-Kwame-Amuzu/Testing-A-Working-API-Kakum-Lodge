# syntax=docker/dockerfile:1

# Test-runner image for the Kakum Lodge API black-box test suite.
# The application under test is NOT bundled here: point BASE_URI at a running instance.
FROM maven:3.9.16-eclipse-temurin-21 AS deps

WORKDIR /work
COPY api-tests/ /work/
# Resolve dependencies, plugins and the Surefire JUnit Platform provider without
# executing any test, so the runtime stage can run the suite offline.
RUN mvn -B -q dependency:get -Dartifact=org.apache.maven.surefire:surefire-junit-platform:3.5.6 \
    && mvn -B -q -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false test


FROM maven:3.9.16-eclipse-temurin-21

ENV BASE_URI=http://localhost:8080 \
    HOME=/home/ubuntu \
    MAVEN_OPTS="-Xmx512m"

WORKDIR /work

# The Temurin image already provides `ubuntu` with UID 1000, matching the
# GitHub Actions runner user so mounted Allure result directories stay
# writable from both sides.
RUN mkdir -p /work/target/allure-results \
    && chown -R ubuntu:ubuntu /work

COPY --from=deps --chown=ubuntu:ubuntu /root/.m2 /home/ubuntu/.m2
COPY --chown=ubuntu:ubuntu api-tests/ /work/

USER ubuntu

# Runs the whole suite against $BASE_URI and exits non-zero on any test failure.
# Raw Allure results are written to /work/target/allure-results.
CMD ["mvn", "-B", "-o", "test"]
