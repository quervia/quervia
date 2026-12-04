FROM eclipse-temurin:21-jre@sha256:d77e090ae1f6970c047b443c6f0a6c1358b0426d44432bb5a7753408cd43de0d
ADD --checksum=sha256:8462f758d9ea49edaded557cec5c687a0a24f004ec371cd4daaeb0534824ea33 \
    https://repo1.maven.org/maven2/com/graphhopper/graphhopper-web/11.1/graphhopper-web-11.1.jar /opt/graphhopper.jar
COPY graphhopper.yml /opt/bicycle.yml
COPY car.yml /opt/car.yml
RUN chmod 0444 /opt/graphhopper.jar /opt/bicycle.yml /opt/car.yml
USER 65534:65534
ENTRYPOINT ["java", "-jar", "/opt/graphhopper.jar"]
CMD ["server", "/opt/bicycle.yml"]
