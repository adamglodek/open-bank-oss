# Runtime image for one service: a fast-jar built on the host, on a plain JRE.
# The build context is <service>/build/quarkus-app, see docker-compose.yml.
FROM eclipse-temurin:25-jre
# The production profile looks for client TLS files at one path per upstream; the demo has one pair.
RUN useradd --system --uid 1001 openbank \
  && mkdir -p /mnt/demo-tls \
  && for name in party aml account fx document sca; do ln -s /mnt/demo-tls "/mnt/${name}-tls"; done
WORKDIR /app
COPY . /app/
USER 1001
CMD ["java", "-jar", "/app/quarkus-run.jar"]
